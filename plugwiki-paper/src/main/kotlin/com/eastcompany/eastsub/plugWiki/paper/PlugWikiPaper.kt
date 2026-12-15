package com.eastcompany.eastsub.plugWiki.paper

import com.eastcompany.eastsub.plugWiki.api.PlugWikiApi
import com.eastcompany.eastsub.plugWiki.core.PlugWikiCore
import com.eastcompany.eastsub.plugWiki.core.WikiConfig
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import org.bukkit.plugin.ServicePriority
import org.bukkit.plugin.java.JavaPlugin
import java.security.SecureRandom
import java.util.Base64

class PlugWikiPaper : JavaPlugin() {

    lateinit var wiki: PlugWikiCore
        private set

    override fun onEnable() {
        saveDefaultConfig()
        wiki = PlugWikiCore(loadWikiConfig(), slF4JLogger)
        withPluginClassLoader { wiki.start() }

        // 同じサーバーの他プラグインから使えるように登録
        server.servicesManager.register(PlugWikiApi::class.java, wiki, this, ServicePriority.Normal)

        lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
            event.registrar().register("plugwiki", "PlugWiki の URL 表示と管理", listOf("wiki"), PlugWikiCommand(this))
        }
    }

    override fun onDisable() {
        server.servicesManager.unregisterAll(this)
        if (::wiki.isInitialized) withPluginClassLoader { wiki.stop() }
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
        var apiKey = c.getString("api-key").orEmpty().trim()
        if (apiKey.isEmpty()) {
            apiKey = generateApiKey()
            c.set("api-key", apiKey)
            saveConfig()
            logger.info("API キーを作成して config.yml に保存しました")
        }
        return WikiConfig(
            pagesDir = dataFolder.toPath().resolve(c.getString("pages-dir", "pages")!!),
            filesDir = dataFolder.toPath().resolve(c.getString("files-dir", "files")!!),
            maxFileMb = c.getInt("max-image-size-mb", 5),
            mcEmoji = c.getBoolean("mc-emoji", true),
            // 空ならこのサーバーのバージョンの画像を使う
            minecraftVersion = c.getString("minecraft-version", "")!!.ifBlank { server.minecraftVersion },
            texturesDir = dataFolder.toPath().resolve("textures"),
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

    // Ktor が内部でクラスを探すときにプラグインのクラスローダーを使わせる
    private inline fun <T> withPluginClassLoader(block: () -> T): T {
        val thread = Thread.currentThread()
        val previous = thread.contextClassLoader
        thread.contextClassLoader = classLoader
        try {
            return block()
        } finally {
            thread.contextClassLoader = previous
        }
    }

    private fun generateApiKey(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
