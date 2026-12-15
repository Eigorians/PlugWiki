package com.eastcompany.eastsub.plugWiki.core

import com.eastcompany.eastsub.plugWiki.api.PageInfo
import com.eastcompany.eastsub.plugWiki.api.PlugWikiApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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
) : PlugWikiApi {
    val baseUrl: String = baseUrl.trim().trimEnd('/')

    private sealed class Op(val key: String) {
        class PutPage(val path: String, val text: String) : Op("page:$path")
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
        }.also { it.scheduleWithFixedDelay(::flushSafely, retrySeconds, retrySeconds.coerceAtLeast(5), TimeUnit.SECONDS) }
        log.info("中継モードで起動しました。ページは {} へ送ります", baseUrl)
    }

    /** 止める前に、残っている分をもう一度だけ送ってみる（最大 5 秒） */
    fun stop() {
        executor?.shutdownNow()
        executor = null
        flush(deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5))
        val left = pendingCount
        if (left > 0) log.warn("メインの Wiki に送れなかった書き込みが {} 件あります（再起動後、プラグインがもう一度送るまで反映されません）", left)
    }

    // ---- PlugWikiApi ----

    override fun putPage(path: String, markdown: String) = enqueue(Op.PutPage(PagePaths.require(path), markdown))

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

    override fun pageUrl(path: String): String = baseUrl + PagePaths.urlPath(PagePaths.require(path))

    override fun fileUrl(path: String): String = baseUrl + PagePaths.fileUrlPath(PagePaths.require(path))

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
            .PUT(HttpRequest.BodyPublishers.ofString(op.text, Charsets.UTF_8)).build()
        is Op.DeletePage -> write("/api/pages/" + PagePaths.encodePath(op.path)).DELETE().build()
        is Op.PutFile -> write("/api/files/" + PagePaths.encodePath(op.path))
            .header("Content-Type", FileStore.typeOf(op.path)!!.contentType)
            .PUT(HttpRequest.BodyPublishers.ofByteArray(op.data)).build()
        is Op.DeleteFile -> write("/api/files/" + PagePaths.encodePath(op.path)).DELETE().build()
    }

    private fun write(path: String) = HttpRequest.newBuilder(URI.create(baseUrl + path))
        .timeout(Duration.ofSeconds(30))
        .header("Authorization", "Bearer $apiKey")
        .header("User-Agent", USER_AGENT)

    private fun get(path: String) = HttpRequest.newBuilder(URI.create(baseUrl + path))
        .timeout(Duration.ofSeconds(10))
        .header("User-Agent", USER_AGENT)
        .GET().build()

    private fun send(req: HttpRequest): HttpResponse<String> =
        http.send(req, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))

    private companion object {
        const val USER_AGENT = "PlugWiki/1.0 (relay)"
    }
}
