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

        // プラグインが足したレシピを「レシピ一覧」に載せる（recipe-list: false で止める）
        if (config.getBoolean("recipe-list", true)) RecipePublisher(this).start()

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

    /** 下書きの反映（中継モードではメインに問い合わせるので裏で行い、結果はメインスレッドで返す） */
    /** /plugwiki logout：その人の Web で編集する許可を全部やめる。中継モードは通信するので非同期で */
    fun logoutPlayer(player: String, by: String, done: (com.eastcompany.eastsub.plugWiki.core.PlugWikiCore.ImageResult) -> Unit) {
        server.scheduler.runTaskAsynchronously(this, Runnable {
            val result = wiki.logoutPlayer(player)
            if (result.ok) logger.info("$by が $player の Wiki の編集の許可をやめました: ${result.message}")
            server.scheduler.runTask(this, Runnable { done(result) })
        })
    }

    /** /plugwiki downloads：中継モードは通信するので非同期で */
    fun downloadReport(sync: Boolean, done: (List<com.eastcompany.eastsub.plugWiki.core.PlugWikiNode.ReportLine>) -> Unit) {
        server.scheduler.runTaskAsynchronously(this, Runnable {
            val lines = wiki.downloadReport(sync)
            server.scheduler.runTask(this, Runnable { done(lines) })
        })
    }

    /** /plugwiki remote：メインの Wiki（独立サーバー）と通信するので非同期で */
    fun remoteReport(action: String, done: (List<com.eastcompany.eastsub.plugWiki.core.PlugWikiNode.ReportLine>) -> Unit) {
        server.scheduler.runTaskAsynchronously(this, Runnable {
            val lines = wiki.remoteReport(action)
            server.scheduler.runTask(this, Runnable { done(lines) })
        })
    }

    /** /plugwiki revert：荒らしの編集をまとめて戻す。ページを読み書きするので非同期で */
    fun revertPlayer(player: String, hours: Long, by: String, apply: Boolean, done: (com.eastcompany.eastsub.plugWiki.core.PlugWikiCore.RevertResult) -> Unit) {
        server.scheduler.runTaskAsynchronously(this, Runnable {
            val result = wiki.revertPlayer(player, hours, by, apply)
            if (apply && result.ok) logger.info("$by が Wiki の $player の編集（$hours 時間）をまとめて戻しました: ${result.message}")
            server.scheduler.runTask(this, Runnable { done(result) })
        })
    }

    /** /plugwiki edit：Web で編集する許可のリンク。中継モードは通信するので非同期で */
    fun issueEditLink(by: String, done: (com.eastcompany.eastsub.plugWiki.core.PlugWikiCore.ImageResult) -> Unit) {
        server.scheduler.runTaskAsynchronously(this, Runnable {
            val result = wiki.issueEditLink(by)
            if (result.ok) logger.info("$by に Wiki を編集する許可のリンクを出しました")
            server.scheduler.runTask(this, Runnable { done(result) })
        })
    }

    /** /plugwiki image：URL から画像を取るので非同期で実行し、結果はメインスレッドで返す */
    fun addImage(name: String, url: String, by: String, done: (com.eastcompany.eastsub.plugWiki.core.PlugWikiCore.ImageResult) -> Unit) {
        server.scheduler.runTaskAsynchronously(this, Runnable {
            val result = wiki.addImage(name, url, by)
            if (result.ok) logger.info("$by が Wiki の一時置き場に画像「$name」を入れました: $url")
            server.scheduler.runTask(this, Runnable { done(result) })
        })
    }

    private fun newServerId(): String =
        "srv-" + java.util.HexFormat.of().formatHex(ByteArray(3).also { java.security.SecureRandom().nextBytes(it) })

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
        // このサーバーの ID（配る zip の置き場に付けて、どのサーバーが送ったかを見分ける）。無ければ作って保存する
        var serverId = c.getString("server-id").orEmpty().trim()
        if (!WikiConfig.validServerId(serverId)) {
            if (serverId.isNotEmpty()) logger.warning("server-id「$serverId」は使えないので、作り直します（${WikiConfig.SERVER_ID_RULE}）")
            serverId = newServerId()
            c.set("server-id", serverId)
            saveConfig()
            logger.info("このサーバーの ID を「$serverId」にして config.yml に保存しました（lobby などに変えても構いません）")
        }
        // この Wiki（ネットワーク）の ID。メインの Wiki だけが使う（GitHub に上げる zip をネットワークごとに分ける）
        var hostId = c.getString("host-id").orEmpty().trim()
        if (mode == WikiConfig.Mode.SERVER && !WikiConfig.validHostId(hostId)) {
            if (hostId.isNotEmpty()) logger.warning("host-id「$hostId」は使えないので、作り直します（${WikiConfig.HOST_ID_RULE}）")
            hostId = WikiConfig.newId("host")
            c.set("host-id", hostId)
            saveConfig()
            logger.info("この Wiki の ID を「$hostId」にして config.yml に保存しました")
        }
        return WikiConfig(
            mode = mode,
            serverId = serverId,
            hostId = hostId.ifEmpty { "main" },
            githubRepo = c.getString("github-repo").orEmpty().trim(),
            githubToken = c.getString("github-token").orEmpty().trim(),
            githubKeep = c.getInt("github-keep", 2),
            githubCheckHours = c.getLong("github-check-hours", 5),
            relayUrl = c.getString("relay-url").orEmpty().trim(),
            relayRetrySeconds = c.getLong("relay-retry-seconds", 30),
            pagesDir = dataFolder.toPath().resolve(c.getString("pages-dir", "pages")!!),
            filesDir = dataFolder.toPath().resolve(c.getString("files-dir", "files")!!),
            maxFileMb = c.getInt("max-image-size-mb", 5),
            editSessionDays = c.getInt("edit-session-days", 7),
            // 空ならプラグインフォルダの image-inbox。絶対パスも書ける（D:/wiki-inbox など）
            inboxDir = c.getString("image-inbox-dir").orEmpty().trim().ifEmpty { null }?.let { dataFolder.toPath().resolve(it) },
            mcEmoji = c.getBoolean("mc-emoji", true),
            // 空ならこのサーバーのバージョンの画像を使う
            minecraftVersion = c.getString("minecraft-version", "")!!.ifBlank { server.minecraftVersion },
            texturesDir = dataFolder.toPath().resolve("textures"),
            pluginJar = file.toPath(),
            // 書いていなければ resourcepacks と addon（[] と書けば使わない）
            resourcePackDirs = (if (c.isSet("resource-pack-dirs")) c.getStringList("resource-pack-dirs") else WikiConfig.DEFAULT_PACK_DIRS)
                .map { it.trim() }.filter { it.isNotEmpty() }.map { dataFolder.toPath().resolve(it) },
            apiKey = apiKey,
            host = c.getString("host", "0.0.0.0")!!,
            port = c.getInt("port", 8080),
            title = c.getString("title", "PlugWiki")!!,
            publicUrl = c.getString("public-url").orEmpty(),
            allowHtml = c.getBoolean("allow-html", false),
            recentCount = c.getInt("recent-count", 10),
            atwikiMenuUrl = c.getString("atwiki-menu-url").orEmpty().trim(),
            atwikiMenuIntervalMinutes = c.getLong("atwiki-menu-interval-minutes", 5),
            rateLimitPerMinute = c.getInt("rate-limit-per-minute", 120),
            previewLimitPerMinute = c.getInt("preview-limit-per-minute", 60),
            maxConcurrentRenders = c.getInt("max-concurrent-renders", 2),
            downloadsDir = dataFolder.toPath().resolve(c.getString("downloads-dir", "downloads")!!),
            maxDownloadMb = c.getInt("max-download-size-mb", 100),
            downloadLimitPerMinute = c.getInt("download-limit-per-minute", 10),
            downloadRequireToken = c.getBoolean("download-require-token", true),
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
