package com.eastcompany.eastsub.plugWiki.standalone

import com.eastcompany.eastsub.plugWiki.core.PlugWikiCore
import com.eastcompany.eastsub.plugWiki.core.RemoteAdmin
import com.eastcompany.eastsub.plugWiki.core.WikiConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.Logger
import java.lang.management.ManagementFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.jar.JarFile

/**
 * 独立サーバーの管理（/plugwiki remote ...）。
 *
 * - restart / update / rollback：systemd や起動スクリプト（start.bat / start.sh）の下で動いていれば、終了コード 75 で終わり、起動し直しは任せる。
 *   そうでなければ（java -jar で直に起動したときなど）、同じ起動のしかたで新しいプロセスを立ち上げてから終わる（relaunch）
 * - update は GitHub の公式のリリースから PlugWiki-Standalone.jar を取り、GitHub が出す SHA-256 と合うときだけ入れ替える。
 *   API キーを知っている人でも、公式のリリース以外のプログラムは入れられない
 * - 入れ替える前の jar は `<名前>.old.jar` に残し、rollback で戻せる
 */
internal class StandaloneAdmin(
    private val wiki: PlugWikiCore,
    private val log: Logger,
    /** 設定ファイルを読み直して WikiConfig を作る。間違いがあれば IllegalArgumentException */
    private val reloadConfig: () -> WikiConfig,
    /** 今の設定（環境変数と設定ファイル）。update の取り先や、起動し直してもらえるかを見る */
    private val settings: () -> Map<String, String>,
    /** 動いている jar。1 つの jar で動いていなければ null（update と rollback は使えない） */
    private val jar: Path?,
    private val version: String,
    private val apiBase: String = "https://api.github.com",
    /** プロセスを終わらせる（テストでは差し替える） */
    private val exit: (Int) -> Unit = { code -> System.exit(code) },
    private val exitDelayMillis: Long = 1000,
    /** 起動してからの時間（ミリ秒） */
    private val uptimeMillis: () -> Long = { ManagementFactory.getRuntimeMXBean().uptime },
    /** 見張り役がいないときに、自分で新しいプロセスを立ち上げる。できなければ null（テストなど） */
    private val relaunch: (() -> Unit)? = null,
) : RemoteAdmin {

    private val http = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(10))
        .build()

    @Volatile
    private var stopping = false

    @Volatile
    private var cachedRelease: Pair<Long, Release>? = null

    internal data class Release(val tag: String, val version: String, val assetUrl: String?, val sha256: String?)

    // ---- RemoteAdmin ----

    override fun status(): List<String> = buildList {
        add("独立サーバー PlugWiki v$version" + (jar?.let { "（${it.fileName}）" } ?: "（1 つの jar で動いていないので、update と rollback は使えません）"))
        add("動いている時間: " + uptime(uptimeMillis()))
        val rt = Runtime.getRuntime()
        add("メモリ: ${(rt.totalMemory() - rt.freeMemory()) / MB}MB 使用 / 上限 ${rt.maxMemory() / MB}MB")
        add("ページ: ${wiki.listPages().size}")
        runCatching { latestRelease(force = false) }.fold(
            { r ->
                add(
                    if (isNewer(r.version, version)) "最新のリリース: ${r.tag}。remote update で替えられます"
                    else "最新のリリース ${r.tag} と同じか、それより新しい版です",
                )
            },
            { add("最新のリリースを確かめられませんでした: ${it.message}") },
        )
        jar?.let(::oldJar)?.takeIf { Files.isRegularFile(it) }?.let {
            add("前の版 v${jarVersion(it) ?: "?"} が残っています（remote rollback で戻せます）")
        }
        add(
            when {
                supervised() -> "起動し直し: systemd や起動スクリプトが起動し直します（restart / update / rollback が使えます）"
                relaunch != null -> "起動し直し: 見張り役がいないので、自分で新しいプロセスを立ち上げてから終わります（restart / update / rollback が使えます）"
                else -> "systemd で動いていないので、restart / update / rollback は使えません（ほかの仕組みで起動し直すなら PLUGWIKI_SUPERVISED=true）"
            },
        )
    }

    @Synchronized
    override fun reload(): List<String> {
        checkNotStopping()
        val old = wiki.config
        val c = try {
            reloadConfig()
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("設定に間違いがあるので、読み直しませんでした: ${e.message}")
        }
        // 立ち上げ直すと、この応答を返している Web サーバーも止まるので、返してから少し待って行う
        Thread({
            Thread.sleep(500)
            runCatching { wiki.reconfigure(c) }.onFailure { log.error("設定の読み直しに失敗しました", it) }
            log.info("設定を読み直しました（/plugwiki remote reload）")
        }, "PlugWiki-reload").apply { isDaemon = false }.start()
        return buildList {
            add("設定を読み直しました。Web サーバーを立ち上げ直しています（数秒）")
            if (c.port != old.port || c.host != old.host) add("待ち受けが ${old.host}:${old.port} → ${c.host}:${c.port} に変わります。中継のサーバーの relay-url も直してください")
            if (c.apiKey != old.apiKey) add("API キーが変わりました。中継のサーバーの config.yml の api-key も直さないと、これからは断られます")
        }
    }

    @Synchronized
    override fun restart(): List<String> {
        checkCanStop()
        requireSupervised()
        scheduleExit("remote restart")
        return listOf("起動し直します。数秒から数十秒で戻ります（remote status で確かめられます）")
    }

    @Synchronized
    override fun update(): List<String> {
        checkCanStop()
        requireSupervised()
        val jar = requireJar()
        val r = latestRelease(force = true)
        if (!isNewer(r.version, version)) return listOf("もう最新です（今 v$version、最新のリリース ${r.tag}）")
        val url = r.assetUrl ?: throw IllegalStateException("リリース ${r.tag} に $ASSET がありません")
        val expected = r.sha256 ?: throw IllegalStateException("GitHub がリリース ${r.tag} の $ASSET のハッシュを出していないので、入れ替えません")

        val next = jar.resolveSibling(jar.fileName.toString() + ".new")
        try {
            val res = http.send(
                HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(2)).header("User-Agent", userAgent()).GET().build(),
                HttpResponse.BodyHandlers.ofFile(next),
            )
            if (res.statusCode() != 200) throw IllegalStateException("$ASSET を落とせませんでした（HTTP ${res.statusCode()}）")
            val actual = sha256(next)
            if (!actual.equals(expected, ignoreCase = true)) {
                throw IllegalStateException("落とした $ASSET の SHA-256 が、GitHub の出しているものと合いません。入れ替えません")
            }
            if (jarTitle(next) != TITLE) throw IllegalStateException("落としたファイルが PlugWiki-Standalone の jar ではありません。入れ替えません")
            Files.copy(jar, oldJar(jar), StandardCopyOption.REPLACE_EXISTING)
            try {
                Files.move(next, jar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: Exception) {
                throw IllegalStateException("jar を入れ替えられませんでした: ${e.message}（Windows では動いている jar を替えられません）")
            }
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("${r.tag} を取れませんでした: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            Files.deleteIfExists(next)
        }
        log.info("v{} から {} に入れ替えました（/plugwiki remote update）。起動し直します", version, r.tag)
        scheduleExit("remote update")
        return listOf(
            "v$version → ${r.tag} に入れ替えました（SHA-256 を確かめました）。起動し直します",
            "困ったときは remote rollback で v$version に戻せます",
        )
    }

    @Synchronized
    override fun rollback(): List<String> {
        checkCanStop()
        requireSupervised()
        val jar = requireJar()
        val old = oldJar(jar)
        if (!Files.isRegularFile(old)) throw IllegalStateException("前の版の jar（${old.fileName}）がありません")
        val oldVersion = jarVersion(old) ?: "?"
        val swap = jar.resolveSibling(jar.fileName.toString() + ".swap")
        try {
            Files.copy(jar, swap, StandardCopyOption.REPLACE_EXISTING)
            Files.move(old, jar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            Files.move(swap, old, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            Files.deleteIfExists(swap)
            throw IllegalStateException("jar を入れ替えられませんでした: ${e.message}")
        }
        log.info("v{} から v{} に戻しました（/plugwiki remote rollback）。起動し直します", version, oldVersion)
        scheduleExit("remote rollback")
        return listOf("v$version → v$oldVersion に戻しました。起動し直します", "もう一度 remote rollback をすると v$version に戻ります")
    }

    // ---- 中身 ----

    private fun checkNotStopping() {
        if (stopping) throw IllegalStateException("起動し直している途中です。少し待ってから remote status で確かめてください")
    }

    /** 止める操作は、起動して 1 分たってから（起動し直しのくり返しを防ぐ） */
    private fun checkCanStop() {
        checkNotStopping()
        if (uptimeMillis() < MIN_UPTIME_MILLIS) throw IllegalStateException("起動したばかりです。1 分ほど待ってからやり直してください")
    }

    private fun supervised(): Boolean {
        val s = settings()
        return !s["INVOCATION_ID"].isNullOrBlank() || s["PLUGWIKI_SUPERVISED"].equals("true", ignoreCase = true)
    }

    private fun requireSupervised() {
        if (!supervised() && relaunch == null) {
            throw IllegalStateException("systemd で動いていないので、止めると止まったままになります。systemd で動かすか、ほかの仕組みで起動し直すなら PLUGWIKI_SUPERVISED=true にしてください")
        }
    }

    private fun requireJar(): Path =
        jar ?: throw IllegalStateException("1 つの jar（PlugWiki-Standalone.jar）で動いていないので、入れ替えられません")

    /** 応答を返してから終わる。終わるときに wiki.stop()（シャットダウンフック）が走る */
    private fun scheduleExit(reason: String) {
        stopping = true
        Thread({
            Thread.sleep(exitDelayMillis)
            if (supervised()) {
                log.info("終わります（{}）。systemd や起動スクリプトが起動し直します", reason)
                exit(EXIT_RESTART)
            } else {
                val ok = runCatching { relaunch!!() }.onFailure { log.error("新しいプロセスを立ち上げられませんでした。止めずに動き続けます", it) }.isSuccess
                if (ok) {
                    log.info("終わります（{}）。新しいプロセスが、このプロセスが終わるのを待ってから起動します", reason)
                    exit(0)
                } else {
                    stopping = false
                }
            }
        }, "PlugWiki-exit").apply { isDaemon = false }.start()
    }

    /** GitHub の最新のリリース（10 分覚えておく） */
    internal fun latestRelease(force: Boolean): Release {
        val now = System.nanoTime()
        cachedRelease?.let { (at, r) -> if (!force && now - at < Duration.ofMinutes(10).toNanos()) return r }
        val repo = settings()["PLUGWIKI_UPDATE_REPO"]?.takeIf { it.isNotBlank() } ?: DEFAULT_REPO
        val res = http.send(
            HttpRequest.newBuilder(URI.create("$apiBase/repos/$repo/releases/latest"))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", userAgent())
                .GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        if (res.statusCode() != 200) throw IllegalStateException("GitHub（$repo）が HTTP ${res.statusCode()} を返しました")
        val o = Json.parseToJsonElement(res.body()).jsonObject
        val tag = o["tag_name"]!!.jsonPrimitive.content
        val asset = o["assets"]?.jsonArray?.map { it.jsonObject }?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull == ASSET }
        val digest = asset?.get("digest")?.jsonPrimitive?.contentOrNull
        val r = Release(
            tag = tag,
            version = tag.removePrefix("v"),
            assetUrl = asset?.get("browser_download_url")?.jsonPrimitive?.contentOrNull,
            sha256 = digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
        )
        cachedRelease = now to r
        return r
    }

    private fun userAgent() = "PlugWiki-Standalone/$version"

    companion object {
        const val ASSET = "PlugWiki-Standalone.jar"
        const val TITLE = "PlugWiki-Standalone"
        const val DEFAULT_REPO = "a-server-dev/PlugWiki"
        /** 起動し直してほしいときの終わり方（0 以外なので、systemd の Restart=on-failure でも起動し直す） */
        const val EXIT_RESTART = 75
        const val MIN_UPTIME_MILLIS = 60_000L
        private const val MB = 1024 * 1024

        fun oldJar(jar: Path): Path = jar.resolveSibling(jar.fileName.toString().removeSuffix(".jar") + ".old.jar")

        /** a が b より新しい版か（1.2.10 > 1.2.9。数字でないところは 0 とみなす） */
        fun isNewer(a: String, b: String): Boolean {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val x = parts(a)
            val y = parts(b)
            for (i in 0 until maxOf(x.size, y.size)) {
                val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
                if (d != 0) return d > 0
            }
            return false
        }

        fun sha256(file: Path): String {
            val md = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(file).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return HexFormat.of().formatHex(md.digest())
        }

        fun jarTitle(file: Path): String? = manifest(file, "Implementation-Title")

        fun jarVersion(file: Path): String? = manifest(file, "Implementation-Version")

        private fun manifest(file: Path, key: String): String? =
            runCatching { JarFile(file.toFile()).use { it.manifest?.mainAttributes?.getValue(key) } }.getOrNull()

        fun uptime(millis: Long): String {
            val m = millis / 60_000
            val d = m / (60 * 24)
            val h = m / 60 % 24
            return (if (d > 0) "$d 日 " else "") + (if (d > 0 || h > 0) "$h 時間 " else "") + "${m % 60} 分"
        }
    }
}
