package com.eastcompany.eastsub.plugWiki.velocity

import com.eastcompany.eastsub.plugWiki.api.PageInfo
import com.eastcompany.eastsub.plugWiki.api.PlugWikiApi
import com.eastcompany.eastsub.plugWiki.core.PlugWikiNode
import com.eastcompany.eastsub.plugWiki.core.WikiConfig
import com.google.inject.Inject
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import com.velocitypowered.api.plugin.annotation.DataDirectory
import com.velocitypowered.api.proxy.ProxyServer
import org.slf4j.Logger
import org.yaml.snakeyaml.Yaml
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.util.Base64

/**
 * Velocity 版。Paper 版と同じ config.yml で、同じ Wiki（または中継）を動かす。
 *
 * 同じプロキシの他プラグインからは、velocity-plugin.json で plugwiki に依存し、plugwiki-api だけを compileOnly にして
 * `proxy.pluginManager.getPlugin("plugwiki").get().instance.get() as PlugWikiApi` で使える（中継モードでも同じ）。
 */
class PlugWikiVelocity @Inject constructor(
    private val proxy: ProxyServer,
    private val logger: Logger,
    @param:DataDirectory private val dataDir: Path,
) : PlugWikiApi {

    lateinit var wiki: PlugWikiNode
        private set

    private val configFile: Path get() = dataDir.resolve("config.yml")

    @Subscribe
    fun onInitialize(event: ProxyInitializeEvent) {
        saveDefaultConfig()
        wiki = PlugWikiNode(loadWikiConfig(), logger)
        withPluginClassLoader { wiki.start() }

        val commands = proxy.commandManager
        commands.register(
            commands.metaBuilder("vwiki").plugin(this).build(),
            PlugWikiCommand(this),
        )
    }

    // 他プラグイン向け: そのまま Wiki（または中継）に渡す
    override fun getPage(path: String): String? = wiki.getPage(path)
    override fun putPage(path: String, markdown: String) = wiki.putPage(path, markdown)
    override fun publishPage(path: String, markdown: String) = wiki.publishPage(path, markdown)
    override fun deletePage(path: String): Boolean = wiki.deletePage(path)
    override fun listPages(): List<PageInfo> = wiki.listPages()
    override fun pageUrl(path: String): String = wiki.pageUrl(path)
    override fun putFile(path: String, data: ByteArray) = wiki.putFile(path, data)
    override fun deleteFile(path: String): Boolean = wiki.deleteFile(path)
    override fun listFiles(): List<String> = wiki.listFiles()
    override fun fileUrl(path: String): String = wiki.fileUrl(path)
    override fun putDownload(name: String, file: Path) = wiki.putDownload(name, file)
    override fun getDownload(name: String) = wiki.getDownload(name)
    override fun downloadUrl(name: String, maxUses: Int, validFor: java.time.Duration): String? = wiki.downloadUrl(name, maxUses, validFor)
    override fun downloadUrl(name: String, maxUses: Int, validFor: java.time.Duration, player: java.util.UUID?): String? =
        wiki.downloadUrl(name, maxUses, validFor, player)
    override fun addDownloadListener(listener: java.util.function.Consumer<com.eastcompany.eastsub.plugWiki.api.DownloadEvent>) = wiki.addDownloadListener(listener)
    override fun removeDownloadListener(listener: java.util.function.Consumer<com.eastcompany.eastsub.plugWiki.api.DownloadEvent>) = wiki.removeDownloadListener(listener)
    override fun deleteDownload(name: String): Boolean = wiki.deleteDownload(name)
    override fun listDownloads() = wiki.listDownloads()

    @Subscribe
    fun onShutdown(event: ProxyShutdownEvent) {
        if (::wiki.isInitialized) withPluginClassLoader { wiki.stop() }
        PlugWikiNode.releaseThreads()
    }

    /** config.yml を読み直して Web サーバーを再起動する（重いので非同期で） */
    fun reloadWiki(done: () -> Unit) {
        val newConfig = loadWikiConfig()
        proxy.scheduler.buildTask(this, Runnable {
            withPluginClassLoader { wiki.reconfigure(newConfig) }
            done()
        }).schedule()
    }

    /** 下書きの反映（中継モードではメインに問い合わせるので裏で行う） */
    /** /vwiki logout：その人の Web で編集する許可を全部やめる（中継モードは通信するので、別スレッドで） */
    fun logoutPlayer(player: String, by: String, done: (com.eastcompany.eastsub.plugWiki.core.PlugWikiCore.ImageResult) -> Unit) {
        proxy.scheduler.buildTask(this, Runnable {
            val result = wiki.logoutPlayer(player)
            if (result.ok) logger.info("{} が {} の Wiki の編集の許可をやめました: {}", by, player, result.message)
            done(result)
        }).schedule()
    }

    /** /vwiki downloads：中継モードは通信するので、別スレッドで実行する */
    fun downloadReport(sync: Boolean, done: (List<com.eastcompany.eastsub.plugWiki.core.PlugWikiNode.ReportLine>) -> Unit) {
        proxy.scheduler.buildTask(this, Runnable { done(wiki.downloadReport(sync)) }).schedule()
    }

    /** /vwiki remote：メインの Wiki（独立サーバー）と通信するので、別スレッドで */
    fun remoteReport(action: String, done: (List<com.eastcompany.eastsub.plugWiki.core.PlugWikiNode.ReportLine>) -> Unit) {
        proxy.scheduler.buildTask(this, Runnable { done(wiki.remoteReport(action)) }).schedule()
    }

    /** /vwiki revert：ページを読み書きするので、別スレッドで実行する */
    fun revertPlayer(player: String, hours: Long, by: String, apply: Boolean, done: (com.eastcompany.eastsub.plugWiki.core.PlugWikiCore.RevertResult) -> Unit) {
        proxy.scheduler.buildTask(this, Runnable {
            val result = wiki.revertPlayer(player, hours, by, apply)
            if (apply && result.ok) logger.info("{} が Wiki の {} の編集（{} 時間）をまとめて戻しました: {}", by, player, hours, result.message)
            done(result)
        }).schedule()
    }

    /** /vwiki edit：Web で編集する許可のリンク（中継モードは通信するので、別スレッドで） */
    fun issueEditLink(by: String, done: (com.eastcompany.eastsub.plugWiki.core.PlugWikiCore.ImageResult) -> Unit) {
        proxy.scheduler.buildTask(this, Runnable {
            val result = wiki.issueEditLink(by)
            if (result.ok) logger.info("{} に Wiki を編集する許可のリンクを出しました", by)
            done(result)
        }).schedule()
    }

    /** /vwiki image <名前> <URL>：URL から画像を取るので、別スレッドで実行する */
    fun addImage(name: String, url: String, by: String, done: (com.eastcompany.eastsub.plugWiki.core.PlugWikiCore.ImageResult) -> Unit) {
        proxy.scheduler.buildTask(this, Runnable {
            val result = wiki.addImage(name, url, by)
            if (result.ok) logger.info("{} が Wiki の一時置き場に画像「{}」を入れました: {}", by, name, url)
            done(result)
        }).schedule()
    }

    private fun saveDefaultConfig() {
        if (Files.exists(configFile)) return
        Files.createDirectories(dataDir)
        javaClass.getResourceAsStream("/config.yml")!!.use { Files.copy(it, configFile) }
    }

    private fun loadWikiConfig(): WikiConfig {
        val c: Map<String, Any?> = Files.newBufferedReader(configFile).use { Yaml().load(it) } ?: emptyMap()
        fun str(key: String, def: String = "") = c[key]?.toString()?.trim() ?: def
        fun int(key: String, def: Int) = (c[key] as? Number)?.toInt() ?: str(key).toIntOrNull() ?: def
        fun long(key: String, def: Long) = (c[key] as? Number)?.toLong() ?: str(key).toLongOrNull() ?: def
        fun bool(key: String, def: Boolean) = c[key] as? Boolean ?: str(key).toBooleanStrictOrNull() ?: def

        val mode = when (str("mode", "server").lowercase()) {
            "relay" -> WikiConfig.Mode.RELAY
            else -> WikiConfig.Mode.SERVER
        }
        var apiKey = str("api-key")
        if (mode == WikiConfig.Mode.RELAY && apiKey.isEmpty()) {
            logger.error("中継モードには、メインの Wiki の api-key を config.yml に設定してください")
        } else if (apiKey.isEmpty()) {
            apiKey = generateApiKey()
            saveApiKey(apiKey)
            logger.info("API キーを作成して config.yml に保存しました")
        }
        // このサーバーの ID（配る zip の置き場に付けて、どのサーバーが送ったかを見分ける）。無ければ作って保存する
        var serverId = str("server-id")
        if (!WikiConfig.validServerId(serverId)) {
            if (serverId.isNotEmpty()) logger.warn("server-id「{}」は使えないので、作り直します（{}）", serverId, WikiConfig.SERVER_ID_RULE)
            serverId = "proxy-" + java.util.HexFormat.of().formatHex(ByteArray(3).also { SecureRandom().nextBytes(it) })
            saveValue("server-id", serverId)
            logger.info("このプロキシの ID を「{}」にして config.yml に保存しました（proxy などに変えても構いません）", serverId)
        }
        // この Wiki（ネットワーク）の ID。メインの Wiki だけが使う（GitHub に上げる zip をネットワークごとに分ける）
        var hostId = str("host-id")
        if (mode == WikiConfig.Mode.SERVER && !WikiConfig.validHostId(hostId)) {
            if (hostId.isNotEmpty()) logger.warn("host-id「{}」は使えないので、作り直します（{}）", hostId, WikiConfig.HOST_ID_RULE)
            hostId = WikiConfig.newId("host")
            saveValue("host-id", hostId)
            logger.info("この Wiki の ID を「{}」にして config.yml に保存しました", hostId)
        }
        return WikiConfig(
            mode = mode,
            serverId = serverId,
            hostId = hostId.ifEmpty { "main" },
            githubRepo = str("github-repo"),
            githubToken = str("github-token"),
            githubKeep = int("github-keep", 2),
            githubCheckHours = long("github-check-hours", 5),
            relayUrl = str("relay-url"),
            relayRetrySeconds = long("relay-retry-seconds", 30),
            pagesDir = dataDir.resolve(str("pages-dir", "pages")),
            filesDir = dataDir.resolve(str("files-dir", "files")),
            maxFileMb = int("max-image-size-mb", 5),
            editSessionDays = int("edit-session-days", 7),
            inboxDir = str("image-inbox-dir", "").trim().ifEmpty { null }?.let { dataDir.resolve(it) },
            mcEmoji = bool("mc-emoji", true),
            // プロキシにはマイクラのバージョンがないので、空なら最新のリリース
            minecraftVersion = str("minecraft-version"),
            texturesDir = dataDir.resolve("textures"),
            // /download/PlugWiki.jar はテストサーバー用の Paper 版なので、Velocity 版の jar は配らない（GitHub を案内する）
            pluginJar = null,
            // 書いていなければ resourcepacks と addon（[] と書けば使わない）
            resourcePackDirs = (if ("resource-pack-dirs" in c) (c["resource-pack-dirs"] as? List<*>).orEmpty().map { it.toString() } else WikiConfig.DEFAULT_PACK_DIRS)
                .map { it.trim() }.filter { it.isNotEmpty() }.map { dataDir.resolve(it) },
            apiKey = apiKey,
            host = str("host", "0.0.0.0"),
            port = int("port", 8080),
            title = str("title", "PlugWiki"),
            publicUrl = str("public-url"),
            allowHtml = bool("allow-html", false),
            recentCount = int("recent-count", 10),
            atwikiMenuUrl = str("atwiki-menu-url"),
            atwikiMenuIntervalMinutes = long("atwiki-menu-interval-minutes", 5),
            rateLimitPerMinute = int("rate-limit-per-minute", 120),
            previewLimitPerMinute = int("preview-limit-per-minute", 60),
            maxConcurrentRenders = int("max-concurrent-renders", 2),
            downloadsDir = dataDir.resolve(str("downloads-dir", "downloads")),
            maxDownloadMb = int("max-download-size-mb", 100),
            downloadLimitPerMinute = int("download-limit-per-minute", 10),
            downloadRequireToken = bool("download-require-token", true),
        )
    }

    /** コメントを残したまま api-key の行だけ書き換える */
    private fun saveApiKey(key: String) = saveValue("api-key", key)

    /** コメントを残したまま、[key] の行だけ書き換える（無ければ最後に足す） */
    private fun saveValue(key: String, value: String) {
        val lines = Files.readAllLines(configFile)
        val i = lines.indexOfFirst { it.startsWith("$key:") }
        if (i >= 0) lines[i] = "$key: \"$value\"" else lines += "$key: \"$value\""
        Files.write(configFile, lines)
    }

    /** Paper 版と同じく、Web サーバーの起動・停止は使い捨てのスレッドで（プラグインのクラスローダーを使わせる） */
    private fun <T> withPluginClassLoader(block: () -> T): T {
        var result: Result<T>? = null
        val t = Thread({ result = runCatching(block) }, "PlugWiki-lifecycle")
        t.contextClassLoader = javaClass.classLoader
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
