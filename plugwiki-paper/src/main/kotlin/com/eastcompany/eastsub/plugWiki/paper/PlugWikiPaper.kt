package com.eastcompany.eastsub.plugWiki.paper

import com.eastcompany.eastsub.plugWiki.api.PlugWikiApi
import com.eastcompany.eastsub.plugWiki.core.PlugWikiNode
import com.eastcompany.eastsub.plugWiki.core.WikiConfig
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import org.bukkit.plugin.ServicePriority
import org.bukkit.plugin.java.JavaPlugin
import java.security.SecureRandom
import java.util.Base64

class PlugWikiPaper : JavaPlugin() {

    lateinit var wiki: PlugWikiNode
        private set

    override fun onEnable() {
        saveDefaultConfig()
        wiki = PlugWikiNode(loadWikiConfig(), slF4JLogger)
        withPluginClassLoader { wiki.start() }

        // 同じサーバーの他プラグインから使えるように登録（中継モードでも同じ PlugWikiApi）
        server.servicesManager.register(PlugWikiApi::class.java, wiki, this, ServicePriority.Normal)

        lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
            event.registrar().register("plugwiki", "PlugWiki の URL 表示と管理", listOf("wiki"), PlugWikiCommand(this))
        }
    }

    override fun onDisable() {
        server.servicesManager.unregisterAll(this)
        if (::wiki.isInitialized) withPluginClassLoader { wiki.stop() }
        // /reload で古い PlugWiki がメモリに残らないよう、裏のスレッドも止める
        PlugWikiNode.releaseThreads()
    }

    /** config.yml を読み直して Web サーバーを再起動する（重いので非同期で） */
    fun reloadWiki(done: () -> Unit) {
        val newConfig = loadWikiConfig()
        server.scheduler.runTaskAsynchronously(this, Runnable {
            withPluginClassLoader { wiki.reconfigure(newConfig) }
            server.scheduler.runTask(this, Runnable(done))
        })
    }

    private fun loadWikiConfig(): WikiConfig {
        reloadConfig()
        val c = config
        val mode = when (c.getString("mode", "server")!!.trim().lowercase()) {
            "relay" -> WikiConfig.Mode.RELAY
            else -> WikiConfig.Mode.SERVER
        }
        var apiKey = c.getString("api-key").orEmpty().trim()
        if (mode == WikiConfig.Mode.RELAY && apiKey.isEmpty()) {
            logger.severe("中継モードには、メインの Wiki の api-key を config.yml に設定してください")
        } else if (apiKey.isEmpty()) {
            apiKey = generateApiKey()
            c.set("api-key", apiKey)
            saveConfig()
            logger.info("API キーを作成して config.yml に保存しました")
        }
        return WikiConfig(
            mode = mode,
            relayUrl = c.getString("relay-url").orEmpty().trim(),
            relayRetrySeconds = c.getLong("relay-retry-seconds", 30),
            pagesDir = dataFolder.toPath().resolve(c.getString("pages-dir", "pages")!!),
            filesDir = dataFolder.toPath().resolve(c.getString("files-dir", "files")!!),
            maxFileMb = c.getInt("max-image-size-mb", 5),
            mcEmoji = c.getBoolean("mc-emoji", true),
            // 空ならこのサーバーのバージョンの画像を使う
            minecraftVersion = c.getString("minecraft-version", "")!!.ifBlank { server.minecraftVersion },
            texturesDir = dataFolder.toPath().resolve("textures"),
            pluginJar = file.toPath(),
            apiKey = apiKey,
            host = c.getString("host", "0.0.0.0")!!,
            port = c.getInt("port", 8080),
            title = c.getString("title", "PlugWiki")!!,
            publicUrl = c.getString("public-url").orEmpty(),
            allowHtml = c.getBoolean("allow-html", false),
            recentCount = c.getInt("recent-count", 10),
            atwikiMenuUrl = c.getString("atwiki-menu-url").orEmpty().trim(),
            atwikiMenuIntervalMinutes = c.getLong("atwiki-menu-interval-minutes", 5),
        )
    }

    /**
     * Web サーバーの起動・停止は、使い捨てのスレッドで行う（Ktor が内部でクラスを探すときは、プラグインのクラスローダーを使わせる）。
     * Ktor（コルーチン）は動かしたスレッドに自分のデータを残すので、サーバーのメインスレッドで動かすと、
     * /reload のたびに古い PlugWiki がメモリに残ってしまう。スレッドごと捨てれば残らない。
     */
    private fun <T> withPluginClassLoader(block: () -> T): T {
        var result: Result<T>? = null
        val t = Thread({ result = runCatching(block) }, "PlugWiki-lifecycle")
        t.contextClassLoader = classLoader
        t.isDaemon = true
        t.start()
        t.join()
        return result!!.getOrThrow()
    }

    private fun generateApiKey(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
