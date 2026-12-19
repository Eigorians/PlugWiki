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

    private fun create(c: WikiConfig): PlugWikiApi = when (c.mode) {
        WikiConfig.Mode.SERVER -> PlugWikiCore(c, log)
        WikiConfig.Mode.RELAY -> RelayWiki(c.relayUrl, c.apiKey, log, c.relayRetrySeconds, c.publicUrl)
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

    /** ゲーム内に出す Wiki の URL */
    val publicBaseUrl: String
        get() = relay?.linkBaseUrl ?: config.baseUrl

    val isRunning: Boolean
        get() = core?.isRunning ?: (relay != null)

    /** /plugwiki status 用の 1 行 */
    fun statusLine(): String = when (val w = current) {
        is PlugWikiCore -> {
            val state = if (w.isRunning) "起動中" else "停止中"
            "メインモード / $state / ${config.host}:${config.port} / ${w.listPages().size} ページ"
        }
        is RelayWiki -> {
            val error = w.lastError?.let { " / 最後のエラー: $it" }.orEmpty()
            "中継モード / 送り先 ${w.baseUrl} / 送信待ち ${w.pendingCount} 件$error"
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

    /** `/plugwiki edit`：Web で編集する許可のリンクを作る（中継モードは通信するので、メインスレッドで呼ばない） */
    fun issueEditLink(by: String): PlugWikiCore.ImageResult = when (val w = current) {
        is PlugWikiCore -> w.issueEditLink(by)
        is RelayWiki -> w.issueEditLink(by)
        else -> PlugWikiCore.ImageResult(false, "編集の許可を出せません")
    }

    /** `/plugwiki logout <プレイヤー>`：その人の編集の許可を全部やめる（中継モードは通信するので、メインスレッドで呼ばない） */
    fun logoutPlayer(player: String): PlugWikiCore.ImageResult = when (val w = current) {
        is PlugWikiCore -> w.logoutPlayer(player)
        is RelayWiki -> w.logoutPlayer(player)
        else -> PlugWikiCore.ImageResult(false, "許可をやめられません")
    }

    /** `/plugwiki image <名前> <URL>`：画像を一時置き場に入れる（通信するので、メインスレッドで呼ばない） */
    fun addImage(name: String, url: String, by: String): PlugWikiCore.ImageResult = when (val w = current) {
        is PlugWikiCore -> w.addImage(name, url, by)
        is RelayWiki -> w.addImage(name, url, by)
        else -> PlugWikiCore.ImageResult(false, "画像を入れられません")
    }

    override fun deletePage(path: String): Boolean = current.deletePage(path)
    override fun listPages(): List<PageInfo> = current.listPages()
    override fun pageUrl(path: String): String = current.pageUrl(path)
    override fun putFile(path: String, data: ByteArray) = current.putFile(path, data)
    override fun deleteFile(path: String): Boolean = current.deleteFile(path)
    override fun listFiles(): List<String> = current.listFiles()
    override fun fileUrl(path: String): String = current.fileUrl(path)

    companion object {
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
