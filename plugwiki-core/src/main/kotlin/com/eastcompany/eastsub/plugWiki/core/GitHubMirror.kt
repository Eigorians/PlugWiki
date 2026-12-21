package com.eastcompany.eastsub.plugWiki.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.slf4j.Logger
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 配る zip を GitHub のリリースにも上げて、プレイヤーにはそこから落としてもらう（この Wiki の回線を使わない）。
 *
 * - リリースはネットワーク（host-id）ごとに 1 つ（タグ `plugwiki-<host-id>`）。1 つのリポジトリを、ほかのネットワークと使っても混ざらない。
 * - zip の名前は `<サーバー ID>__<プラグイン名>__<ファイル名>-<SHA-1 の頭 12 文字>.zip`。どれが同じ版かは SHA-1 で決める。
 * - 上げている途中に中身が変わったら、終わってから最新の 1 つだけを上げ直す。新しい版を上げたら、[keep] 個まで残して古いものを消す。
 * - [checkHours] ごとに、GitHub が最新か確かめ、違えば上げ直す。
 * - private のリポジトリでも、トークンで数分だけ使える URL をもらって、プレイヤーをそこへ送る（[redirectUrl]）。
 */
internal class GitHubMirror(
    private val repo: String,
    private val token: String,
    private val hostId: String,
    private val keep: Int,
    private val checkHours: Long,
    private val store: () -> DownloadStore,
    private val log: Logger,
    private val api: String = "https://api.github.com",
    private val uploads: String = "https://uploads.github.com",
) {
    /** GitHub に上がっている、今の版の zip */
    data class Asset(val id: Long, val name: String, val createdAt: Instant)

    /** 置き場の名前（`サーバー ID/プラグイン名/ファイル名.zip`）→ 今の版の GitHub の zip */
    private val current = ConcurrentHashMap<String, Asset>()

    /** 上げ直しを待っている名前（同じ名前は 1 つにまとめる） */
    private val queued = ConcurrentHashMap.newKeySet<String>()

    /** 数分だけ使える URL を少しの間使い回す（GitHub の API を呼びすぎない）。zip の ID → (URL, もらった時刻) */
    private val signed = ConcurrentHashMap<Long, Pair<String, Instant>>()

    @Volatile
    private var releaseId: Long? = null

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var lastCheck: Instant? = null
        private set

    @Volatile
    private var failures = 0

    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "PlugWiki-github").apply { isDaemon = true }
    }

    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build()

    val tag: String get() = "plugwiki-$hostId"

    fun start() {
        worker.scheduleWithFixedDelay({ runCatching { checkAll() } }, 5, checkHours.coerceAtLeast(1) * 3600, TimeUnit.SECONDS)
    }

    fun stop() {
        worker.shutdownNow()
    }

    /** zip が置かれた・変わった。少し待ってから上げる（続けて置かれたら、最後の 1 つだけ） */
    fun changed(name: String) {
        if (queued.add(name)) worker.schedule({ queued.remove(name); runCatching { upload(name) } }, 3, TimeUnit.SECONDS)
    }

    /** zip を消した。GitHub からも消す */
    fun deleted(name: String) {
        current.remove(name)
        worker.execute { runCatching { prune(name, keepCount = 0) } }
    }

    /** `/plugwiki downloads sync`：今すぐ全部確かめて、古いものを上げ直す。終わるまで待つ */
    fun syncNow(): List<String> = worker.submit<List<String>> { checkAll() }.get(10, TimeUnit.MINUTES)

    /** 今の版が GitHub にあるか（無ければ、この Wiki から配る） */
    fun state(name: String, sha1: String): State = when {
        current[name]?.name == assetName(name, sha1) -> State.GITHUB
        name in queued -> State.UPLOADING
        else -> State.LOCAL
    }

    enum class State(val label: String) { GITHUB("GitHub"), UPLOADING("GitHub に上げ中"), LOCAL("この Wiki") }

    /**
     * プレイヤーを送る先の、数分だけ使える URL。GitHub にまだ無い・もらえないなら null（この Wiki から配る）。
     * 通信するので、メインスレッドでは呼ばない
     */
    fun redirectUrl(name: String, sha1: String): String? {
        val asset = current[name]?.takeIf { it.name == assetName(name, sha1) } ?: return null
        signed[asset.id]?.let { (url, at) -> if (Duration.between(at, Instant.now()) < SIGNED_REUSE) return url }
        return try {
            val res = http.send(request("/repos/$repo/releases/assets/${asset.id}").setHeader("Accept", "application/octet-stream").GET().build(), HttpResponse.BodyHandlers.discarding())
            val location = res.headers().firstValue("Location").orElse(null)
            if (res.statusCode() in 300..399 && location != null) {
                signed[asset.id] = location to Instant.now()
                location
            } else {
                if (res.statusCode() == 404) current.remove(name, asset)
                log.warn("GitHub から {} の URL をもらえませんでした（HTTP {}）。この Wiki から配ります", asset.name, res.statusCode())
                null
            }
        } catch (e: Exception) {
            log.warn("GitHub から {} の URL をもらえませんでした（{}）。この Wiki から配ります", asset.name, e.toString())
            null
        }
    }

    // ---- ここから下は worker のスレッドで動く ----

    /** 全部の zip について、GitHub が最新か確かめ、違えば上げる。古い版を片付ける */
    private fun checkAll(): List<String> = guarded {
        val assets = listAssets()
        val local = store().list()
        val out = mutableListOf<String>()
        var uploaded = 0
        val failed = mutableListOf<String>()
        for (e in local) {
            val want = assetName(e.name, e.sha1)
            val found = assets.firstOrNull { it.name == want }
            if (found != null) {
                current[e.name] = found
                runCatching { prune(e.name, keep, assets) }
            } else if (runCatching { upload(e.name) }.isSuccess) {
                uploaded++
            } else {
                failed += e.name
            }
        }
        lastCheck = Instant.now()
        out += "GitHub（$repo のリリース $tag）を確かめました: zip ${local.size} 個のうち、$uploaded 個を上げ直しました"
        if (failed.isNotEmpty()) out += "上げられなかった zip: ${failed.joinToString()}（${lastError ?: "原因不明"}）。この Wiki から配っています"
        out
    }

    private fun upload(name: String) {
        guarded {
            // 上げている途中に中身が変わったら、もう一度（最新の 1 つだけを上げる）
            repeat(3) {
                val e = store().get(name) ?: return@guarded
                val file = store().file(name) ?: return@guarded
                val want = assetName(name, e.sha1)
                val existing = listAssets().firstOrNull { it.name == want }
                val asset = existing ?: run {
                    val rel = ensureRelease()
                    val url = "$uploads/repos/$repo/releases/$rel/assets?name=" + URLEncoder.encode(want, Charsets.UTF_8)
                    val req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(10))
                        .header("Authorization", "Bearer $token").header("Accept", "application/vnd.github+json")
                        .header("X-GitHub-Api-Version", API_VERSION).header("User-Agent", USER_AGENT)
                        .header("Content-Type", "application/zip")
                        .POST(HttpRequest.BodyPublishers.ofFile(file)).build()
                    val res = http.send(req, HttpResponse.BodyHandlers.ofString())
                    when (res.statusCode()) {
                        201 -> parseAsset(Json.parseToJsonElement(res.body()).jsonObject)
                        // 同じ名前がもう上がっている（ほかのスレッドや前の起動が上げた）
                        422 -> listAssets().firstOrNull { it.name == want } ?: fail("上げられませんでした（HTTP 422）: $want")
                        else -> fail("上げられませんでした（HTTP ${res.statusCode()}）: $want ${res.body().take(200)}")
                    }.also { log.info("GitHub に {} を上げました（{}）", want, repo) }
                }
                if (store().get(name)?.sha1 != e.sha1) return@repeat
                current[name] = asset
                prune(name, keep)
                return@guarded
            }
        }
    }

    /** [name] の古い版を、新しいものから [keepCount] 個まで残して消す */
    private fun prune(name: String, keepCount: Int, known: List<Asset>? = null) {
        guarded {
            val prefix = assetPrefix(name)
            val mine = (known ?: listAssets()).filter { it.name.startsWith(prefix) && VERSION.matches(it.name.removePrefix(prefix)) }
                .sortedByDescending { it.createdAt }
            val cur = current[name]
            // 今の版は必ず残す
            val keepSet = (listOfNotNull(cur) + mine.filter { it.id != cur?.id }).take(keepCount.coerceAtLeast(0)).map { it.id }.toSet()
            for (a in mine) {
                if (a.id in keepSet) continue
                val res = http.send(request("/repos/$repo/releases/assets/${a.id}").DELETE().build(), HttpResponse.BodyHandlers.discarding())
                if (res.statusCode() == 204 || res.statusCode() == 404) log.info("GitHub から古い {} を消しました", a.name)
                else log.warn("GitHub から {} を消せませんでした（HTTP {}）", a.name, res.statusCode())
            }
        }
    }

    private fun ensureRelease(): Long {
        releaseId?.let { return it }
        val get = http.send(request("/repos/$repo/releases/tags/$tag").GET().build(), HttpResponse.BodyHandlers.ofString())
        val id = when (get.statusCode()) {
            200 -> Json.parseToJsonElement(get.body()).jsonObject["id"]!!.jsonPrimitive.long
            404 -> {
                val body = buildJsonObject {
                    put("tag_name", tag)
                    put("name", "PlugWiki の配布（$hostId）")
                    put("body", "PlugWiki が自動で管理しています。手で消したり上げたりしないでください。")
                    put("prerelease", true)
                }
                val res = http.send(
                    request("/repos/$repo/releases").header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                when (res.statusCode()) {
                    201 -> Json.parseToJsonElement(res.body()).jsonObject["id"]!!.jsonPrimitive.long.also { log.info("GitHub（{}）にリリース {} を作りました", repo, tag) }
                    422 -> fail("リリースを作れません。リポジトリが空なら、README などのコミットを 1 つ入れてください（HTTP 422）")
                    else -> fail("リリースを作れません（HTTP ${res.statusCode()}）")
                }
            }
            401 -> fail("トークンが違うか、期限が切れています（HTTP 401）")
            403 -> fail("トークンに書く権限がありません。Contents: Read and write を付けてください（HTTP 403）")
            else -> fail("リリースを調べられません（HTTP ${get.statusCode()}）。リポジトリ名 $repo とトークンを確かめてください")
        }
        releaseId = id
        return id
    }

    private fun listAssets(): List<Asset> {
        val rel = ensureRelease()
        val out = mutableListOf<Asset>()
        var page = 1
        while (true) {
            val res = http.send(request("/repos/$repo/releases/$rel/assets?per_page=100&page=$page").GET().build(), HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() == 404) {
                // リリースが消された。次は作り直す
                releaseId = null
                fail("リリース $tag が見つかりません（消されたかもしれません）")
            }
            if (res.statusCode() != 200) fail("リリースの中身を調べられません（HTTP ${res.statusCode()}）")
            val arr = Json.parseToJsonElement(res.body()).jsonArray
            arr.forEach { out += parseAsset(it.jsonObject) }
            if (arr.size < 100) break
            page++
        }
        return out
    }

    private fun parseAsset(o: JsonObject) = Asset(
        o["id"]!!.jsonPrimitive.long,
        o["name"]!!.jsonPrimitive.content,
        runCatching { Instant.parse(o["created_at"]!!.jsonPrimitive.content) }.getOrDefault(Instant.EPOCH),
    )

    private fun request(path: String): HttpRequest.Builder = HttpRequest.newBuilder(URI.create(api + path))
        .timeout(Duration.ofSeconds(30))
        .header("Authorization", "Bearer $token")
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", API_VERSION)
        .header("User-Agent", USER_AGENT)

    private fun fail(message: String): Nothing = throw GitHubException(message)

    private class GitHubException(message: String) : RuntimeException(message)

    /** 失敗を数えてログに出す。続けて失敗したら目立つように */
    private fun <T> guarded(block: () -> T): T {
        try {
            return block().also {
                if (failures > 0) log.info("GitHub（{}）に、また送れるようになりました", repo)
                failures = 0
                lastError = null
            }
        } catch (e: Exception) {
            failures++
            val msg = (e as? GitHubException)?.message ?: e.toString()
            lastError = msg
            if (failures >= 3) log.error("GitHub（{}）に {} 回続けて失敗しています。この Wiki から配っています: {}", repo, failures, msg)
            else log.warn("GitHub（{}）: {}。この Wiki から配ります", repo, msg)
            throw e
        }
    }

    companion object {
        private const val API_VERSION = "2022-11-28"
        private const val USER_AGENT = "PlugWiki"

        /** 数分だけ使える URL を使い回す長さ（GitHub の URL はおよそ 5 分で切れる） */
        private val SIGNED_REUSE: Duration = Duration.ofSeconds(60)

        private val VERSION = Regex("^[0-9a-f]{12}\\.zip$")

        /** `srv/Plugin/pack.zip` → `srv__Plugin__pack-` */
        fun assetPrefix(name: String): String = name.removeSuffix(".zip").replace("/", "__") + "-"

        /** `srv/Plugin/pack.zip` と SHA-1 → `srv__Plugin__pack-<SHA-1 の頭 12 文字>.zip` */
        fun assetName(name: String, sha1: String): String = assetPrefix(name) + sha1.take(12) + ".zip"
    }
}
