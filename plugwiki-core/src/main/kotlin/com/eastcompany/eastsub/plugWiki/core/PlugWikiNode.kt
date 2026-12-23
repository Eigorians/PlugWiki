package com.eastcompany.eastsub.plugWiki.core

import com.eastcompany.eastsub.plugWiki.api.PageInfo
import com.eastcompany.eastsub.plugWiki.api.PlugWikiApi
import org.slf4j.Logger

/**
 * プラットフォーム（Paper など）に登録する PlugWiki の本体。config の mode で中身を切り替える。
 * - SERVER: [PlugWikiCore]（このサーバーで Wiki を公開する）
 * - RELAY: [RelayWiki]（メインの Wiki へ送る）
 *
 * 他プラグインから見るといつも同じ PlugWikiApi なので、reload でモードを変えても登録し直さなくてよい。
 */
class PlugWikiNode(config: WikiConfig, private val log: Logger) : PlugWikiApi {
    @Volatile
    var config: WikiConfig = config
        private set

    @Volatile
    private var current: PlugWikiApi = create(config)

    /** メインモードのときの Wiki 本体（中継モードなら null） */
    val core: PlugWikiCore? get() = current as? PlugWikiCore

    val relay: RelayWiki? get() = current as? RelayWiki

    /** 落とされた知らせを受け取るプラグイン（設定を読み直して中身が替わっても、付け直す） */
    private val downloadListeners = java.util.concurrent.CopyOnWriteArrayList<java.util.function.Consumer<com.eastcompany.eastsub.plugWiki.api.DownloadEvent>>()

    /** 登録された画面（設定を読み直して中身が替わっても、登録し直す） */
    private val apps = java.util.concurrent.ConcurrentHashMap<String, com.eastcompany.eastsub.plugWiki.api.WikiApp>()

    private fun create(c: WikiConfig): PlugWikiApi = when (c.mode) {
        WikiConfig.Mode.SERVER -> PlugWikiCore(c, log)
        WikiConfig.Mode.RELAY -> RelayWiki(c.relayUrl, c.apiKey, log, c.relayRetrySeconds, c.publicUrl, c.serverId, c.priority)
    }.also { api ->
        downloadListeners?.forEach(api::addDownloadListener)
        apps?.forEach { (name, app) -> runCatching { api.registerApp(name, app) } }
    }

    @Synchronized
    fun start() {
        when (val w = current) {
            is PlugWikiCore -> w.start()
            is RelayWiki -> try {
                w.start()
            } catch (e: IllegalArgumentException) {
                log.error("中継モードを開始できません: {}", e.message)
            }
        }
    }

    @Synchronized
    fun stop() {
        when (val w = current) {
            is PlugWikiCore -> w.stop()
            is RelayWiki -> w.stop()
        }
    }

    @Synchronized
    fun reconfigure(newConfig: WikiConfig) {
        stop()
        config = newConfig
        current = create(newConfig)
        start()
    }

    /** プレイヤーが家の中（LAN・同じマシン）から入っているか。各サーバーが接続元の住所から決める */
    @Volatile
    var isLocalPlayer: (java.util.UUID) -> Boolean = { false }

    /**
     * プレイヤーに渡す URL。家の中から入っている人で、local-url があれば、頭の public-url を local-url に替える
     */
    fun urlFor(url: String, player: java.util.UUID?): String {
        val local = config.localUrl.trim().trimEnd('/')
        if (player == null || local.isEmpty()) return url
        val base = publicBaseUrl
        if (!url.startsWith(base) || !runCatching { isLocalPlayer(player) }.getOrDefault(false)) return url
        return local + url.substring(base.length)
    }

    /** ゲーム内に出す Wiki の URL */
    val publicBaseUrl: String
        get() = relay?.linkBaseUrl ?: config.baseUrl

    val isRunning: Boolean
        get() = core?.isRunning ?: (relay != null)

    /** /plugwiki status 用の 1 行 */
    fun statusLine(): String = when (val w = current) {
        is PlugWikiCore -> {
            val state = if (w.isRunning) "起動中" else "停止中"
            "メインモード / $state / ${config.host}:${config.port} / ${w.listPages().size} ページ" +
                w.apps.names().takeIf { it.isNotEmpty() }?.let { " / 画面 " + it.sorted().joinToString(", ") }.orEmpty()
        }
        is RelayWiki -> {
            val error = w.lastError?.let { " / 最後のエラー: $it" }.orEmpty()
            "中継モード / 送り先 ${w.baseUrl} / 送信待ち ${w.pendingCount} 件$error" + w.appStatus()?.let { " / $it" }.orEmpty()
        }
        else -> "不明"
    }

    // ---- PlugWikiApi（今のモードに渡す） ----
    override fun getPage(path: String): String? = current.getPage(path)
    override fun putPage(path: String, markdown: String) = current.putPage(path, markdown)
    override fun publishPage(path: String, markdown: String) = current.publishPage(path, markdown)

    /** `/plugwiki revert <プレイヤー> [時間]`：荒らしの編集をまとめて戻す（中継モードは通信するので、メインスレッドで呼ばない） */
    fun revertPlayer(player: String, hours: Long, by: String, apply: Boolean): PlugWikiCore.RevertResult = when (val w = current) {
        is PlugWikiCore -> w.revertPlayer(player, java.time.Instant.now().minus(java.time.Duration.ofHours(hours)), by, apply)
        is RelayWiki -> w.revertPlayer(player, hours, by, apply)
        else -> PlugWikiCore.RevertResult(false, "戻せません")
    }

    /** ゲーム内に出す文 */
    fun revertLines(r: PlugWikiCore.RevertResult): List<String> = RevertJson.lines(r)

    /** `/plugwiki login`：Web で編集する許可のリンクを作る（中継モードは通信するので、メインスレッドで呼ばない） */
    fun issueEditLink(by: String, admin: Boolean = false, uuid: java.util.UUID? = null): PlugWikiCore.ImageResult = when (val w = current) {
        is PlugWikiCore -> w.issueEditLink(by, admin, uuid)
        is RelayWiki -> w.issueEditLink(by, admin, uuid)
        else -> PlugWikiCore.ImageResult(false, "編集の許可を出せません")
    }

    /** `/plugwiki logout <プレイヤー>`：その人の編集の許可を全部やめる（中継モードは通信するので、メインスレッドで呼ばない） */
    fun logoutPlayer(player: String): PlugWikiCore.ImageResult = when (val w = current) {
        is PlugWikiCore -> w.logoutPlayer(player)
        is RelayWiki -> w.logoutPlayer(player)
        else -> PlugWikiCore.ImageResult(false, "許可をやめられません")
    }

    /** `/plugwiki downloads` の 1 行（[url] があればクリックで開ける） */
    data class ReportLine(val text: String, val url: String? = null, val ok: Boolean = true)

    /**
     * `/plugwiki remote <操作>`：メインの Wiki が独立サーバーなら、その状態を見たり、読み直し・起動し直し・更新をしたりする。
     * 中継モードは通信するので、メインスレッドで呼ばない
     */
    fun remoteReport(action: String): List<ReportLine> {
        if (action !in RemoteAdmin.ACTIONS) {
            return listOf(ReportLine("使い方: remote <${RemoteAdmin.ACTIONS.joinToString("|")}>", ok = false))
        }
        // このサーバー自身がメインの Wiki なら、独立サーバーにはつながっていない
        val r = relay ?: return listOf(
            ReportLine("このサーバーがメインの Wiki です（独立サーバーにはつながっていません）。設定の読み直しは reload を使ってください", ok = false),
        )
        val (ok, lines) = r.remoteAdmin(action)
        return lines.map { ReportLine(it, ok = ok) }
    }

    /**
     * `/plugwiki downloads [sync]`：配っている zip と、どこから配っているか（中継モードは通信するので、メインスレッドで呼ばない）。
     * [sync] なら、先に GitHub が最新か確かめて、古いものを上げ直す
     */
    fun downloadReport(sync: Boolean = false): List<ReportLine> {
        val from = if (relay != null) "メインの Wiki（${relay!!.baseUrl}）" else "このサーバー"
        val synced = if (!sync) emptyList() else (core?.githubSync() ?: relay?.githubSync().orEmpty()).map { ReportLine(it) }
        val list = try {
            current.listDownloads()
        } catch (e: Exception) {
            return synced + ReportLine("配っている zip を調べられません: $e", ok = false)
        }
        // GitHub の状態（使っていなければ null）。名前（サーバー ID/プラグイン名/ファイル名）→ どこから配っているか
        val github: Pair<String, Map<String, String>>? = core?.let { c ->
            c.githubSummary()?.let { s -> s to list.associate { d -> (d.server + "/" + d.name) to (c.githubState(d.server + "/" + d.name, d.sha1)?.label ?: "") } }
        } ?: relay?.githubInfo()
        val me = config.serverId
        if (list.isEmpty()) return synced + ReportLine("配っている zip はありません（$from。このサーバーの ID は $me）")
        val time = java.time.format.DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(java.time.ZoneId.systemDefault())
        val duplicates = core?.duplicateServerIds().orEmpty()
        return buildList {
            addAll(synced)
            add(ReportLine("配っている zip: ${list.size} 個（置き場は $from）"))
            if (github == null) add(ReportLine("GitHub には上げていません。どれも置き場から配っています"))
            else add(ReportLine(github.first, ok = !github.first.contains("⚠")))
            for ((server, ofServer) in list.groupBy { it.server }.toSortedMap(compareBy({ it != me }, { it }))) {
                add(ReportLine("サーバー $server" + if (server == me) "（このサーバー）" else ""))
                if (server in duplicates) {
                    add(ReportLine("  ⚠ この ID のサーバーが 2 つあります。zip が上書きし合うので、片方の server-id を変えてください", ok = false))
                }
                for ((plugin, files) in ofServer.groupBy { it.name.substringBefore('/') }) {
                    add(ReportLine("  [$plugin]"))
                    for (d in files) {
                        val src = github?.second?.get(d.server + "/" + d.name)?.takeIf { it.isNotEmpty() }?.let { "  [$it から]" }.orEmpty()
                        add(ReportLine("    ${d.name.substringAfter('/')}  ${sizeLabel(d.size)}  SHA-1 ${d.sha1.take(12)}  ${time.format(d.updatedAt)} 更新$src", adminUrl(d)))
                    }
                }
            }
        }
    }

    private fun sizeLabel(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> "%.1fMB".format(bytes / 1024.0 / 1024.0)
        bytes >= 1024 -> "%.1fKB".format(bytes / 1024.0)
        else -> "${bytes}B"
    }

    override fun deletePage(path: String): Boolean = current.deletePage(path)
    override fun listPages(): List<PageInfo> = current.listPages()
    override fun pageUrl(path: String): String = current.pageUrl(path)
    override fun putFile(path: String, data: ByteArray) = current.putFile(path, data)
    override fun deleteFile(path: String): Boolean = current.deleteFile(path)
    override fun listFiles(): List<String> = current.listFiles()
    override fun fileUrl(path: String): String = current.fileUrl(path)
    override fun putDownload(name: String, file: java.nio.file.Path) = current.putDownload(name, file)
    override fun getDownload(name: String) = current.getDownload(name)
    override fun downloadUrl(name: String, maxUses: Int, validFor: java.time.Duration): String? = current.downloadUrl(name, maxUses, validFor)
    override fun downloadUrl(name: String, maxUses: Int, validFor: java.time.Duration, player: java.util.UUID?): String? =
        current.downloadUrl(name, maxUses, validFor, player)?.let { urlFor(it, player) }

    override fun addDownloadListener(listener: java.util.function.Consumer<com.eastcompany.eastsub.plugWiki.api.DownloadEvent>) {
        downloadListeners.addIfAbsent(listener)
        current.addDownloadListener(listener)
    }

    override fun removeDownloadListener(listener: java.util.function.Consumer<com.eastcompany.eastsub.plugWiki.api.DownloadEvent>) {
        downloadListeners.remove(listener)
        current.removeDownloadListener(listener)
    }

    /** 管理者がクリックして落とす URL（ほかのサーバーの zip も） */
    private fun adminUrl(d: com.eastcompany.eastsub.plugWiki.api.DownloadInfo): String {
        val full = d.server + "/" + d.name
        return core?.signedDownloadUrl(full, DownloadToken.DEFAULT_USES, DownloadToken.DEFAULT_VALID)
            ?: relay?.signedDownloadUrl(full, DownloadToken.DEFAULT_USES, DownloadToken.DEFAULT_VALID)
            ?: d.url
    }
    override fun deleteDownload(name: String): Boolean = current.deleteDownload(name)
    override fun listDownloads() = current.listDownloads()

    override fun registerApp(name: String, app: com.eastcompany.eastsub.plugWiki.api.WikiApp) {
        current.registerApp(name, app)
        apps[name] = app
    }

    override fun unregisterApp(name: String) {
        apps.remove(name)
        current.unregisterApp(name)
    }

    override fun appUrl(name: String): String = current.appUrl(name)

    companion object {
        /** 家の中の住所か（127.x・10.x・172.16-31.x・192.168.x・リンクローカル・IPv6 の fc00::/7） */
        fun isLocalAddress(a: java.net.InetAddress?): Boolean {
            if (a == null) return false
            if (a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress) return true
            return a is java.net.Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC
        }

        /**
         * プラグインを止めるとき（onDisable）に呼ぶ。Web サーバーが使っていたコルーチンのスレッドを止める。
         * 止めないと、/reload のたびに古いプラグインがスレッドごとメモリに残り、いずれメモリが足りなくなる。
         * 止めた後は Web サーバーを起動できないので、/plugwiki reload（同じプラグインのまま再起動）では呼ばない。
         */
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        fun releaseThreads() {
            kotlinx.coroutines.Dispatchers.shutdown()
        }
    }
}
