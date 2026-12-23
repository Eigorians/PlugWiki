package com.eastcompany.eastsub.plugWiki.core

import com.eastcompany.eastsub.plugWiki.api.PageInfo
import com.eastcompany.eastsub.plugWiki.api.PlugWikiApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.Logger
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 中継モード。同じサーバーのプラグインから受け取ったページを、API キーを付けてメインの Wiki へ送る。
 * 連携するプラグインはキーも送り先も知らなくてよい。
 *
 * - 書き込み（putPage / deletePage / putFile / deleteFile）は送信待ちに入れてすぐ戻り、裏で送る
 * - 同じページへの書き込みが溜まったら、最新の内容だけを送る
 * - メインに届かないときは覚えておき、retrySeconds ごとに送り直す（サーバーを止めると送信待ちは消える）
 * - 読み取り（getPage / listPages / listFiles）はその場でメインに問い合わせる
 */
class RelayWiki(
    baseUrl: String,
    private val apiKey: String,
    private val log: Logger,
    private val retrySeconds: Long = 30,
    publicUrl: String = "",
    /** このサーバーの ID（配る zip の置き場に付ける） */
    val serverId: String = "relay",
    /** このサーバーの優先度（同じページを複数のサーバーが書いたら、大きい方を残す） */
    val priority: Int = 0,
    /** 落とされた知らせを問い合わせる間隔 */
    private val eventsPollMillis: Long = 3000,
) : PlugWikiApi {
    /** このプロセスの印（メインが、同じ server-id のサーバーが 2 つあるのを見つけるため） */
    private val instanceId: String = java.util.UUID.randomUUID().toString()

    /** ページを送る先（同じマシンなら http://localhost:8080 など、中から届く住所） */
    val baseUrl: String = baseUrl.trim().trimEnd('/')

    /** プレイヤーに見せるリンクの先頭。public-url があればそちら、無ければ送り先と同じ */
    val linkBaseUrl: String = publicUrl.trim().trimEnd('/').ifEmpty { this.baseUrl }

    private sealed class Op(val key: String) {
        class PutPage(val path: String, val text: String, val source: Source) : Op("page:$path")
        class DeletePage(val path: String) : Op("page:$path")
        class PutFile(val path: String, val data: ByteArray) : Op("file:$path")
        class DeleteFile(val path: String) : Op("file:$path")
    }

    private val pending = LinkedHashMap<String, Op>()
    private var executor: ScheduledExecutorService? = null

    /** 前回の送信に失敗していたか（失敗のログを毎回出さないため） */
    @Volatile
    private var failing = false

    @Volatile
    var lastError: String? = null
        private set

    private val http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    val pendingCount: Int get() = synchronized(pending) { pending.size }

    fun start() {
        require(baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) { "relay-url が正しくありません: $baseUrl" }
        executor = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "PlugWiki-relay").apply { isDaemon = true }
        }.also {
            it.scheduleWithFixedDelay(::flushSafely, retrySeconds, retrySeconds.coerceAtLeast(5), TimeUnit.SECONDS)
            it.scheduleWithFixedDelay({ runCatching { pollDownloadEvents() } }, eventsPollMillis, eventsPollMillis, TimeUnit.MILLISECONDS)
        }
        log.info("中継モードで起動しました。ページは {} へ送ります", baseUrl)
    }

    /** このサーバーの画面（/app/）。登録されたら、メインの Wiki へ線をつなぐ */
    private val apps = AppConnector(this.baseUrl, apiKey, serverId, log)

    override fun registerApp(name: String, app: com.eastcompany.eastsub.plugWiki.api.WikiApp) = apps.register(name, app)
    override fun unregisterApp(name: String) = apps.unregister(name)
    override fun appUrl(name: String): String = linkBaseUrl + AppProtocol.PREFIX + name + "/"

    /** /plugwiki status 用：画面の名前と、メインの Wiki につながっているか */
    fun appStatus(): String? = apps.names().takeIf { it.isNotEmpty() }?.let { names ->
        "画面 ${names.sorted().joinToString(", ")}（" + (if (apps.connected) "つながっています" else "つながっていません" + (apps.lastError?.let { ": $it" } ?: "")) + "）"
    }

    /** 止める前に、残っている分をもう一度だけ送ってみる（最大 5 秒） */
    fun stop() {
        apps.stop()
        executor?.shutdownNow()
        executor = null
        flush(deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5))
        val left = pendingCount
        if (left > 0) log.warn("メインの Wiki に送れなかった書き込みが {} 件あります（再起動後、プラグインがもう一度送るまで反映されません）", left)
    }

    // ---- PlugWikiApi ----

    override fun putPage(path: String, markdown: String) = enqueue(Op.PutPage(PagePaths.require(path), markdown, Source.LIVE))

    override fun publishPage(path: String, markdown: String) = enqueue(Op.PutPage(PagePaths.require(path), markdown, Source.RESOURCE))

    /** 画像の一時置き場への追加もメインの Wiki で行う（メインが URL から画像を取る。メインスレッドで呼ばない） */
    /** `/plugwiki revert`：メインの Wiki に、荒らしの編集をまとめて戻してもらう */
    fun revertPlayer(player: String, hours: Long, by: String, apply: Boolean): PlugWikiCore.RevertResult {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("player", kotlinx.serialization.json.JsonPrimitive(player))
            put("hours", kotlinx.serialization.json.JsonPrimitive(hours))
            put("by", kotlinx.serialization.json.JsonPrimitive(by))
            put("apply", kotlinx.serialization.json.JsonPrimitive(apply))
        }
        val req = write("/api/revert")
            .header("Content-Type", "application/json")
            .timeout(java.time.Duration.ofSeconds(60))
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()
        val res = try {
            send(req)
        } catch (e: Exception) {
            return PlugWikiCore.RevertResult(false, "メインの Wiki（$baseUrl）に届きません: $e")
        }
        if (res.statusCode() == 401) return PlugWikiCore.RevertResult(false, "メインの Wiki に API キーを断られました。config.yml の api-key を確認してください")
        if (res.statusCode() == 404) return PlugWikiCore.RevertResult(false, "メインの Wiki の PlugWiki が古いため使えません。メインの PlugWiki を更新してください")
        return runCatching { RevertJson.decode(Json.parseToJsonElement(res.body()).jsonObject) }
            .getOrElse { PlugWikiCore.RevertResult(false, "メインの Wiki から思わぬ応答がありました: HTTP ${res.statusCode()}") }
    }

    /** `/plugwiki logout <プレイヤー>`：メインの Wiki で、その人の編集の許可を全部やめてもらう */
    fun logoutPlayer(player: String): PlugWikiCore.ImageResult =
        mainCall("/api/logout", kotlinx.serialization.json.buildJsonObject { put("player", kotlinx.serialization.json.JsonPrimitive(player)) })

    /** `/plugwiki login`：メインの Wiki に、Web で編集する許可のリンクを作ってもらう */
    fun issueEditLink(by: String, admin: Boolean = false, uuid: java.util.UUID? = null): PlugWikiCore.ImageResult =
        mainCall("/api/edit-link", kotlinx.serialization.json.buildJsonObject {
            put("by", kotlinx.serialization.json.JsonPrimitive(by))
            uuid?.let { put("uuid", kotlinx.serialization.json.JsonPrimitive(it.toString())) }
            // 管理者かどうかは、このサーバーの権限で決める（メインは API キーで、このサーバーを信じる）
            put("admin", kotlinx.serialization.json.JsonPrimitive(admin))
        })

    /** メインの Wiki の API を呼び、`ok` / `message` / `url` の答えを受け取る */
    private fun mainCall(api: String, body: kotlinx.serialization.json.JsonObject): PlugWikiCore.ImageResult {
        val req = write(api)
            .header("Content-Type", "application/json")
            .timeout(java.time.Duration.ofSeconds(20))
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()
        val res = try {
            send(req)
        } catch (e: Exception) {
            return PlugWikiCore.ImageResult(false, "メインの Wiki（$baseUrl）に届きません: $e")
        }
        if (res.statusCode() == 401) return PlugWikiCore.ImageResult(false, "メインの Wiki に API キーを断られました。config.yml の api-key を確認してください")
        if (res.statusCode() == 404) return PlugWikiCore.ImageResult(false, "メインの Wiki の PlugWiki が古いため使えません。メインの PlugWiki を更新してください")
        return runCatching {
            val o = Json.parseToJsonElement(res.body()).jsonObject
            PlugWikiCore.ImageResult(
                ok = o["ok"]!!.jsonPrimitive.content.toBoolean(),
                message = o["message"]!!.jsonPrimitive.content,
                url = o["url"]?.jsonPrimitive?.contentOrNull,
            )
        }.getOrElse { PlugWikiCore.ImageResult(false, "メインの Wiki から思わぬ応答がありました: HTTP ${res.statusCode()}") }
    }

    /** 中継モードでは、送信待ちに入れられたら true（メインにページがあったかは分からない） */
    override fun deletePage(path: String): Boolean {
        val p = PagePaths.normalize(path) ?: return false
        enqueue(Op.DeletePage(p))
        return true
    }

    override fun putFile(path: String, data: ByteArray) {
        val type = FileStore.typeOf(path) ?: throw IllegalArgumentException("使えないファイル名です（png / jpg / gif / webp だけ）: $path")
        require(type.matches(data)) { "ファイルの中身が ${type.extensions.first()} ではありません: $path" }
        enqueue(Op.PutFile(PagePaths.require(path), data.copyOf()))
    }

    override fun deleteFile(path: String): Boolean {
        val p = PagePaths.normalize(path) ?: return false
        enqueue(Op.DeleteFile(p))
        return true
    }

    override fun getPage(path: String): String? {
        val p = PagePaths.normalize(path) ?: return null
        // まだ送っていない書き込みがあれば、それが最新
        synchronized(pending) {
            when (val op = pending["page:$p"]) {
                is Op.PutPage -> return op.text
                is Op.DeletePage -> return null
                else -> {}
            }
        }
        val res = runCatching { send(get("/api/pages/" + PagePaths.encodePath(p))) }.getOrNull() ?: return null
        return if (res.statusCode() == 200) res.body() else null
    }

    override fun listPages(): List<PageInfo> {
        val res = runCatching { send(get("/api/pages")) }.getOrNull()?.takeIf { it.statusCode() == 200 } ?: return emptyList()
        return Json.parseToJsonElement(res.body()).jsonArray.map {
            val o = it.jsonObject
            PageInfo(
                o["path"]!!.jsonPrimitive.content,
                o["title"]!!.jsonPrimitive.content,
                Instant.parse(o["lastModified"]!!.jsonPrimitive.content),
            )
        }
    }

    override fun listFiles(): List<String> {
        val res = runCatching { send(get("/api/files")) }.getOrNull()?.takeIf { it.statusCode() == 200 } ?: return emptyList()
        return Json.parseToJsonElement(res.body()).jsonArray.map { it.jsonObject["path"]!!.jsonPrimitive.content }
    }

    override fun pageUrl(path: String): String = linkBaseUrl + PagePaths.urlPath(PagePaths.require(path))

    override fun fileUrl(path: String): String = linkBaseUrl + PagePaths.fileUrlPath(PagePaths.require(path))

    // ---- 配布する zip（URL をすぐ使えるよう、送信待ちにせずその場で送る） ----

    override fun putDownload(name: String, file: java.nio.file.Path): com.eastcompany.eastsub.plugWiki.api.DownloadInfo {
        require(DownloadStore.validApiName(name)) { DownloadStore.NAME_RULE + ": " + name }
        val req = write("/api/downloads/$serverId/$name")
            .header("Content-Type", "application/zip")
            .header(INSTANCE_HEADER, instanceId)
            .timeout(Duration.ofMinutes(10))
            .PUT(HttpRequest.BodyPublishers.ofFile(file))
            .build()
        val res = try {
            send(req)
        } catch (e: Exception) {
            throw IllegalStateException("メインの Wiki（$baseUrl）に zip を送れません: $e", e)
        }
        when (res.statusCode()) {
            200, 201 -> return downloadInfo(Json.parseToJsonElement(res.body()).jsonObject)
            400, 413 -> throw IllegalArgumentException("メインの Wiki に断られました: ${res.body()}")
            401 -> throw IllegalStateException("メインの Wiki に API キーを断られました。config.yml の api-key を確認してください")
            404 -> throw IllegalStateException("メインの Wiki の PlugWiki が古いため使えません。メインの PlugWiki を 1.2.3 以上にしてください")
            else -> throw IllegalStateException("メインの Wiki に zip を送れません: HTTP ${res.statusCode()}")
        }
    }

    /** 一時的な URL。API キーで署名するので、メインの Wiki と通信しない */
    override fun downloadUrl(name: String, maxUses: Int, validFor: Duration): String = downloadUrl(name, maxUses, validFor, null)

    override fun downloadUrl(name: String, maxUses: Int, validFor: Duration, player: java.util.UUID?): String {
        require(DownloadStore.validApiName(name)) { DownloadStore.NAME_RULE + ": " + name }
        return signedDownloadUrl("$serverId/$name", maxUses, validFor, player)
    }

    internal fun signedDownloadUrl(fullName: String, maxUses: Int, validFor: Duration, player: java.util.UUID? = null): String =
        DownloadToken.append(linkBaseUrl + DownloadStore.PREFIX + fullName, DownloadToken.create(apiKey, fullName, maxUses, validFor, player))

    // ---- 落とされた知らせ（メインの Wiki に数秒ごとに問い合わせる。受け取るプラグインがいるときだけ） ----

    private val downloadListeners = java.util.concurrent.CopyOnWriteArrayList<java.util.function.Consumer<com.eastcompany.eastsub.plugWiki.api.DownloadEvent>>()
    private var eventsEpoch: String? = null
    private var eventsAfter = 0L

    override fun addDownloadListener(listener: java.util.function.Consumer<com.eastcompany.eastsub.plugWiki.api.DownloadEvent>) {
        downloadListeners.addIfAbsent(listener)
    }

    override fun removeDownloadListener(listener: java.util.function.Consumer<com.eastcompany.eastsub.plugWiki.api.DownloadEvent>) {
        downloadListeners.remove(listener)
    }

    /** メインの Wiki に、このサーバーの zip が落とされたか問い合わせて、知らせる */
    internal fun pollDownloadEvents() {
        if (downloadListeners.isEmpty()) return
        val req = write("/api/downloads/events?server=$serverId&after=$eventsAfter").timeout(Duration.ofSeconds(10)).GET().build()
        val res = runCatching { send(req) }.getOrNull()?.takeIf { it.statusCode() == 200 } ?: return
        val o = Json.parseToJsonElement(res.body()).jsonObject
        val epoch = o["epoch"]!!.jsonPrimitive.content
        if (eventsEpoch != null && epoch != eventsEpoch) {
            // メインの Wiki が起動し直した（番号が振り直されている）ので、最初から読み直す
            eventsEpoch = epoch
            eventsAfter = 0
            return pollDownloadEvents()
        }
        eventsEpoch = epoch
        eventsAfter = o["next"]!!.jsonPrimitive.content.toLong()
        for (je in o["events"]!!.jsonArray) {
            val e = je.jsonObject
            val event = com.eastcompany.eastsub.plugWiki.api.DownloadEvent(
                e["server"]!!.jsonPrimitive.content, e["name"]!!.jsonPrimitive.content,
                java.util.UUID.fromString(e["player"]!!.jsonPrimitive.content), e["sha1"]!!.jsonPrimitive.content,
                e["completed"]!!.jsonPrimitive.content == "true", e["bytes"]!!.jsonPrimitive.content.toLong(),
                Instant.parse(e["at"]!!.jsonPrimitive.content),
            )
            for (l in downloadListeners) runCatching { l.accept(event) }.onFailure { log.warn("ダウンロードの知らせを受けたプラグインでエラー", it) }
        }
    }

    override fun getDownload(name: String): com.eastcompany.eastsub.plugWiki.api.DownloadInfo? =
        listDownloads().firstOrNull { it.server == serverId && it.name == name }

    override fun deleteDownload(name: String): Boolean {
        if (!DownloadStore.validApiName(name)) return false
        val res = runCatching { send(write("/api/downloads/$serverId/$name").DELETE().build()) }.getOrNull() ?: return false
        return res.statusCode() == 204
    }

    /** メインの Wiki の GitHub の状態（`/plugwiki downloads`）。使っていない・わからなければ null */
    fun githubInfo(): Pair<String, Map<String, String>>? {
        val res = runCatching { send(write("/api/downloads/github").GET().build()) }.getOrNull()?.takeIf { it.statusCode() == 200 } ?: return null
        val o = Json.parseToJsonElement(res.body()).jsonObject
        val summary = o["summary"]?.jsonPrimitive?.contentOrNull ?: return null
        val states = o["states"]?.jsonObject.orEmpty().mapValues { it.value.jsonPrimitive.content }
        return summary to states
    }

    /** `/plugwiki downloads sync`：メインの Wiki に、GitHub を今すぐ確かめてもらう */
    fun githubSync(): List<String> {
        val req = write("/api/downloads/github/sync").timeout(Duration.ofMinutes(10)).POST(HttpRequest.BodyPublishers.noBody()).build()
        val res = runCatching { send(req) }.getOrElse { return listOf("メインの Wiki に届きません: $it") }
        if (res.statusCode() != 200) return listOf("メインの Wiki に頼めませんでした（HTTP ${res.statusCode()}）。メインの PlugWiki が古いかもしれません")
        return Json.parseToJsonElement(res.body()).jsonObject["lines"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
    }

    override fun listDownloads(): List<com.eastcompany.eastsub.plugWiki.api.DownloadInfo> {
        val req = write("/api/downloads").GET().build()
        val res = runCatching { send(req) }.getOrNull()?.takeIf { it.statusCode() == 200 } ?: return emptyList()
        return Json.parseToJsonElement(res.body()).jsonArray.map { downloadInfo(it.jsonObject) }
    }

    /**
     * メインの Wiki（独立サーバー）の管理を呼ぶ（`/plugwiki remote ...`）。通信するので、メインスレッドでは呼ばない。
     * @return 成功したか と、プレイヤーに見せる行
     */
    fun remoteAdmin(action: String): Pair<Boolean, List<String>> {
        require(action in RemoteAdmin.ACTIONS) { "知らない操作です: $action" }
        val builder = write("/api/admin/$action").timeout(Duration.ofMinutes(3)) // update は jar を落とすので長め
        val req = if (action == "status") builder.GET().build() else builder.POST(HttpRequest.BodyPublishers.noBody()).build()
        val res = try {
            send(req)
        } catch (e: Exception) {
            return false to listOf("メインの Wiki（$baseUrl）に届きません: ${e.message ?: e.javaClass.simpleName}")
        }
        return when (res.statusCode()) {
            401 -> false to listOf("メインの Wiki に断られました。config.yml の api-key が、メインの Wiki のキーと合っていません")
            else -> runCatching {
                val o = Json.parseToJsonElement(res.body()).jsonObject
                (o["ok"]!!.jsonPrimitive.content == "true") to o["lines"]!!.jsonArray.map { it.jsonPrimitive.content }
            }.getOrElse {
                false to listOf("メインの Wiki が、この操作に対応していません（HTTP ${res.statusCode()}。PlugWiki が古い可能性があります）")
            }
        }
    }

    /** メインの Wiki の応答から作る。URL はプレイヤーに見せる住所（public-url）に合わせる */
    private fun downloadInfo(o: kotlinx.serialization.json.JsonObject): com.eastcompany.eastsub.plugWiki.api.DownloadInfo {
        val server = o["server"]!!.jsonPrimitive.content
        val name = o["name"]!!.jsonPrimitive.content
        val sha1 = o["sha1"]!!.jsonPrimitive.content
        return com.eastcompany.eastsub.plugWiki.api.DownloadInfo(
            server, name, linkBaseUrl + DownloadStore.urlPath("$server/$name", sha1), sha1,
            o["size"]!!.jsonPrimitive.content.toLong(), Instant.parse(o["updatedAt"]!!.jsonPrimitive.content),
        )
    }

    // ---- 送信 ----

    private fun enqueue(op: Op) {
        synchronized(pending) {
            pending.remove(op.key) // 古い書き込みを捨てて、最新を後ろに並べる
            pending[op.key] = op
        }
        executor?.execute(::flushSafely)
    }

    private fun flushSafely() {
        try {
            flush(deadline = Long.MAX_VALUE)
        } catch (e: Exception) {
            log.warn("メインの Wiki への送信中にエラーが起きました: {}", e.toString())
        }
    }

    /** 送信待ちを前から順に送る。届かなければそこでやめて、次の機会に送り直す */
    @Synchronized
    private fun flush(deadline: Long) {
        while (System.nanoTime() < deadline) {
            val op = synchronized(pending) { pending.values.firstOrNull() } ?: return
            val result = try {
                send(request(op))
            } catch (e: Exception) {
                fail("メインの Wiki（$baseUrl）に届きません: $e")
                return
            }
            val code = result.statusCode()
            when {
                code in 200..299 || (code == 404 && (op is Op.DeletePage || op is Op.DeleteFile)) -> done(op)
                code == 401 -> {
                    fail("メインの Wiki に API キーを断られました（401）。config.yml の api-key がメインの api-key と同じか確認してください")
                    return
                }
                code in 400..499 -> {
                    // 送り直しても通らない（ページ名が不正・大きすぎるなど）ので捨てる
                    log.error("メインの Wiki に断られたので、この書き込みは捨てます: {} → HTTP {} {}", op.key, code, result.body().take(200))
                    done(op)
                }
                else -> {
                    fail("メインの Wiki がエラーを返しました: HTTP $code")
                    return
                }
            }
        }
    }

    private fun done(op: Op) {
        synchronized(pending) { if (pending[op.key] === op) pending.remove(op.key) }
        if (failing) {
            failing = false
            lastError = null
            log.info("メインの Wiki に送れるようになりました（残り {} 件）", pendingCount)
        }
    }

    private fun fail(message: String) {
        lastError = message
        if (!failing) {
            failing = true
            log.warn("{}。{} 秒ごとに送り直します（送信待ち {} 件）", message, retrySeconds, pendingCount)
        }
    }

    private fun request(op: Op): HttpRequest = when (op) {
        is Op.PutPage -> write("/api/pages/" + PagePaths.encodePath(op.path))
            .header("Content-Type", "text/markdown; charset=utf-8")
            .header(SOURCE_HEADER, op.source.id)
            .PUT(HttpRequest.BodyPublishers.ofString(op.text, Charsets.UTF_8)).build()
        is Op.DeletePage -> write("/api/pages/" + PagePaths.encodePath(op.path)).header(SOURCE_HEADER, "plugin").DELETE().build()
        is Op.PutFile -> write("/api/files/" + PagePaths.encodePath(op.path))
            .header("Content-Type", FileStore.typeOf(op.path)!!.contentType)
            .PUT(HttpRequest.BodyPublishers.ofByteArray(op.data)).build()
        is Op.DeleteFile -> write("/api/files/" + PagePaths.encodePath(op.path)).DELETE().build()
    }

    private fun write(path: String) = HttpRequest.newBuilder(URI.create(baseUrl + path))
        .timeout(Duration.ofSeconds(30))
        .header("Authorization", "Bearer $apiKey")
        .header("User-Agent", USER_AGENT)
        .header(SERVER_HEADER, serverId)
        .header(PRIORITY_HEADER, priority.toString())

    private fun get(path: String) = HttpRequest.newBuilder(URI.create(baseUrl + path))
        .timeout(Duration.ofSeconds(10))
        .header("User-Agent", USER_AGENT)
        .GET().build()

    private fun send(req: HttpRequest): HttpResponse<String> =
        http.send(req, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))

    internal companion object {
        const val USER_AGENT = "PlugWiki/1.0 (relay)"

        /** 中継のプロセスの印を送るヘッダー */
        const val INSTANCE_HEADER = "X-PlugWiki-Instance"

        /** 送ったサーバーの ID と優先度（同じページを複数のサーバーが書いたときに比べる） */
        const val SERVER_HEADER = "X-PlugWiki-Server"
        const val PRIORITY_HEADER = "X-PlugWiki-Priority"

        /**
         * 中継から送るページが、説明ページ（resource）か自動更新（live）か（削除は plugin）。
         * メインはこの印で中継からの書き込みと見分け、メインのプラグインが書いたページを優先する
         */
        const val SOURCE_HEADER = "X-PlugWiki-Source"
    }
}
