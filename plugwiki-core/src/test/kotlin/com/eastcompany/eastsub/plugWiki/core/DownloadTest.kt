package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 配布する zip（putDownload と /dl/）。置き場は「サーバー ID/プラグイン名/ファイル名.zip」 */
class DownloadTest {
    private val log = NOPLogger.NOP_LOGGER

    private fun zip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("pack.mcmeta"))
            z.write(text.toByteArray())
            z.closeEntry()
        }
        return out.toByteArray()
    }

    private fun zipFile(text: String): Path = Files.createTempFile("pack", ".zip").also { Files.write(it, zip(text)) }

    private fun sha1(b: ByteArray) = MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }

    private fun config(perMinute: Int = 10, port: Int = 8080, requireToken: Boolean = true) =
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-dl").resolve("pages"), apiKey = "key", mcEmoji = false,
            port = port, host = "127.0.0.1", publicUrl = "https://wiki.example.com", downloadLimitPerMinute = perMinute, serverId = "main",
            downloadRequireToken = requireToken)

    private fun wiki(perMinute: Int = 10, port: Int = 8080, requireToken: Boolean = true) = PlugWikiCore(config(perMinute, port, requireToken), log)

    /** https://wiki.example.com/dl/... → /dl/... */
    private fun local(url: String) = url.removePrefix("https://wiki.example.com")

    private fun relay(port: Int, serverId: String, key: String = "key") =
        RelayWiki("http://127.0.0.1:$port", key, log, publicUrl = "https://wiki.example.com", serverId = serverId, eventsPollMillis = 200)

    @Test
    fun putReplaceListDelete() {
        val w = wiki()
        val first = w.putDownload("Test/pack.zip", zipFile("v1"))
        assertEquals("main", first.server)
        assertEquals("Test/pack.zip", first.name)
        assertEquals(sha1(zip("v1")), first.sha1)
        assertEquals(zip("v1").size.toLong(), first.size)
        assertEquals("https://wiki.example.com/dl/main/Test/pack.zip?v=" + first.sha1.take(12), first.url)

        // 別のプラグインが同じファイル名で送っても、上書きしない
        val other = w.putDownload("Other/pack.zip", zipFile("other"))
        assertEquals(first.sha1, w.getDownload("Test/pack.zip")!!.sha1)
        assertTrue(w.deleteDownload(other.name))

        // 置き換えると SHA-1 と URL が変わる
        val second = w.putDownload("Test/pack.zip", zipFile("v2"))
        assertNotEquals(first.sha1, second.sha1)
        assertNotEquals(first.url, second.url)
        assertEquals(second, w.getDownload("Test/pack.zip"))
        assertEquals(listOf("Test/pack.zip"), w.listDownloads().map { it.name })

        assertTrue(w.deleteDownload("Test/pack.zip"))
        assertNull(w.getDownload("Test/pack.zip"))
        assertFalse(w.deleteDownload("Test/pack.zip"))
        Files.list(w.downloadStore().dir).use { assertEquals(0, it.count(), "空のフォルダーは消す") }
    }

    @Test
    fun refusesBadNamesAndNonZip() {
        val w = wiki()
        for (bad in listOf("pack.zip", "../pack.zip", "Test/pack.txt", "Test/.pack.zip", "Test/パック.zip", "a/b/c.zip", "Test/a..zip", "../Test/pack.zip", "/pack.zip")) {
            assertFailsWith<IllegalArgumentException>(bad) { w.putDownload(bad, zipFile("x")) }
        }
        val notZip = Files.createTempFile("x", ".zip").also { Files.writeString(it, "hello") }
        assertFailsWith<IllegalArgumentException> { w.putDownload("Test/pack.zip", notZip) }
        assertNull(w.getDownload("Test/pack.zip"), "断ったときは何も残さない")
        assertFalse(WikiConfig.validServerId("../x"))
        assertFalse(WikiConfig.validServerId(""))
        assertTrue(WikiConfig.validServerId("lobby-1"))
    }

    @Test
    fun refusesTooLarge() {
        val store = DownloadStore(Files.createTempDirectory("plugwiki-dl-big"), maxBytes = 100)
        val big = ByteArray(200).also { zip("x").copyInto(it) }
        assertFailsWith<IllegalArgumentException> { store.put("main/Test/big.zip", big.inputStream()) }
        assertTrue(store.list().isEmpty())
        Files.list(store.dir).use { assertEquals(0, it.count(), "一時ファイルも空のフォルダーも消す") }
    }

    @Test
    fun servesWithToken() = testApplication {
        val w = wiki(perMinute = 10)
        val info = w.putDownload("Test/pack.zip", zipFile("v1"))
        w.putDownload("Test/addon.zip", zipFile("addon"))
        application { wikiModule(w) }

        // 署名の無い URL では落とせない
        val plain = client.get("/dl/main/Test/pack.zip?v=" + info.sha1.take(12))
        assertEquals(HttpStatusCode.Forbidden, plain.status)
        assertTrue(plain.bodyAsText().contains("サーバーに入ったとき"))

        val url = w.downloadUrl("Test/pack.zip", 2, java.time.Duration.ofMinutes(30))!!
        assertTrue(url.startsWith("https://wiki.example.com/dl/main/Test/pack.zip?v=${info.sha1.take(12)}&t="), url)
        val res = client.get(local(url))
        assertEquals(HttpStatusCode.OK, res.status)
        assertEquals("application/zip", res.headers[HttpHeaders.ContentType])
        assertEquals("\"${info.sha1}\"", res.headers[HttpHeaders.ETag])
        assertContentEquals(zip("v1"), res.readRawBytes())
        assertEquals(HttpStatusCode.OK, client.get(local(url)).status)
        val used = client.get(local(url))
        assertEquals(HttpStatusCode.Forbidden, used.status, "2 回まで")
        assertTrue(used.bodyAsText().contains("使い切りました"))

        // ほかの zip には使えない、書き換えれば断る
        val token = url.substringAfter("&t=")
        assertEquals(HttpStatusCode.Forbidden, client.get("/dl/main/Test/addon.zip?t=$token").status)
        assertEquals(HttpStatusCode.Forbidden, client.get(local(url.replace(".2.", ".9."))).status)
        assertEquals(HttpStatusCode.Forbidden, client.get(local(w.downloadUrl("Test/pack.zip", 1, java.time.Duration.ofSeconds(1))!!).replace(Regex("t=\\d+"), "t=1")).status)

        assertEquals(HttpStatusCode.NotFound, client.get("/dl/main/Test/none.zip").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/dl/Test/pack.zip").status, "サーバー ID の無い URL")
        assertEquals(HttpStatusCode.NotFound, client.get("/dl/..%2Fpages%2Findex.md").status)

        // 管理用の API は API キーが要る
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/downloads").status)
    }

    /** 同じ IP でも、ほかの zip は別に数える（パックをいくつも落とす人が引っかからない） */
    @Test
    fun limitPerFile() = testApplication {
        val w = wiki(perMinute = 2, requireToken = false)
        w.putDownload("Test/pack.zip", zipFile("v1"))
        w.putDownload("Test/addon.zip", zipFile("addon"))
        application { wikiModule(w) }
        repeat(2) { assertEquals(HttpStatusCode.OK, client.get("/dl/main/Test/pack.zip").status, "署名を求めない設定なら、URL だけで落とせる") }
        assertEquals(HttpStatusCode.TooManyRequests, client.get("/dl/main/Test/pack.zip").status, "同じ zip は 1 分に 2 回まで")
        repeat(2) { assertEquals(HttpStatusCode.OK, client.get("/dl/main/Test/addon.zip").status) }
    }

    /** プレイヤー用の URL で落とされたら、同じプロセスのプラグインにすぐ知らせる（落とした版の SHA-1 つき） */
    @Test
    fun notifiesLocalListener() = testApplication {
        val w = wiki()
        val info = w.putDownload("Test/pack.zip", zipFile("v1"))
        application { wikiModule(w) }
        val got = java.util.concurrent.LinkedBlockingQueue<com.eastcompany.eastsub.plugWiki.api.DownloadEvent>()
        w.addDownloadListener { got.add(it) }
        val player = java.util.UUID.randomUUID()

        // プレイヤーの入っていない URL では知らせない
        assertEquals(HttpStatusCode.OK, client.get(local(w.downloadUrl("Test/pack.zip", 1, java.time.Duration.ofMinutes(5))!!)).status)
        val url = w.downloadUrl("Test/pack.zip", 1, java.time.Duration.ofMinutes(5), player)!!
        assertContentEquals(zip("v1"), client.get(local(url)).readRawBytes())
        val e = assertNotNull(got.poll(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("main", e.server)
        assertEquals("Test/pack.zip", e.name)
        assertEquals(player, e.player)
        assertEquals(info.sha1, e.sha1)
        assertTrue(e.completed)
        assertEquals(info.size, e.bytes)
        assertNull(got.poll(300, java.util.concurrent.TimeUnit.MILLISECONDS), "1 回だけ")

        // プレイヤーを書き換えると署名が合わない
        val other = java.util.UUID.randomUUID()
        val forged = w.downloadUrl("Test/pack.zip", 1, java.time.Duration.ofMinutes(5), player)!!.replace(player.toString(), other.toString())
        assertEquals(HttpStatusCode.Forbidden, client.get(local(forged)).status)
    }

    @Test
    fun tokens() {
        val ok = DownloadToken.create("key", "main/Test/pack.zip", 3, java.time.Duration.ofMinutes(30))
        assertTrue(DownloadToken.check("key", "main/Test/pack.zip", ok) is DownloadToken.Check.Ok)
        assertTrue(DownloadToken.check("other", "main/Test/pack.zip", ok) is DownloadToken.Check.Bad, "キーが違う")
        assertTrue(DownloadToken.check("key", "lobby/Test/pack.zip", ok) is DownloadToken.Check.Bad, "ほかのサーバーの zip")
        assertTrue(DownloadToken.check("key", "main/Test/pack.zip", ok.replaceFirst(".3.", ".99.")) is DownloadToken.Check.Bad, "回数を書き換えた")
        assertTrue(DownloadToken.check("key", "main/Test/pack.zip", "abc") is DownloadToken.Check.Bad)
        val later = java.time.Instant.now().plus(java.time.Duration.ofMinutes(31))
        assertEquals("この URL の期限が切れています", (DownloadToken.check("key", "main/Test/pack.zip", ok, later) as DownloadToken.Check.Bad).reason)
        assertFailsWith<IllegalArgumentException> { DownloadToken.create("key", "x", 0, java.time.Duration.ofMinutes(1)) }
        assertFailsWith<IllegalArgumentException> { DownloadToken.create("key", "x", 3, java.time.Duration.ofDays(2)) }

        val uses = TokenUses()
        val c = DownloadToken.check("key", "main/Test/pack.zip", ok) as DownloadToken.Check.Ok
        repeat(3) { assertTrue(uses.tryUse(c)) }
        assertFalse(uses.tryUse(c))
    }

    @Test
    fun commandReport() {
        val port = ServerSocket(0).use { it.localPort }
        val main = PlugWikiNode(config(port = port), log).also { it.start() }
        val lobby = PlugWikiNode(
            WikiConfig(mode = WikiConfig.Mode.RELAY, relayUrl = "http://127.0.0.1:$port", apiKey = "key",
                pagesDir = Files.createTempDirectory("plugwiki-dl-relay"), mcEmoji = false, serverId = "lobby"),
            log,
        ).also { it.start() }
        try {
            assertEquals(listOf("配っている zip はありません（このサーバー。このサーバーの ID は main）"), main.downloadReport().map { it.text })
            val info = main.putDownload("Test/pack.zip", zipFile("v1"))
            lobby.putDownload("Test/pack.zip", zipFile("lobby"))
            val lines = main.downloadReport().map { it.text }
            assertEquals("配っている zip: 2 個。どれも このサーバー から配っています（GitHub にはまだ上げていません）", lines[0])
            assertEquals("サーバー main（このサーバー）", lines[1], "自分のサーバーを先に")
            assertEquals("  [Test]", lines[2])
            assertTrue(lines[3].startsWith("    pack.zip  ${info.size}B  SHA-1 ${info.sha1.take(12)}  "), lines[3])
            assertTrue(main.downloadReport()[3].url!!.contains("&t="), "管理者のリンクは一時的な URL")
            assertEquals("サーバー lobby", lines[4])
            // 中継モードでは、メインの Wiki に問い合わせる
            val r = lobby.downloadReport().map { it.text }
            assertTrue(r[0].contains("メインの Wiki（http://127.0.0.1:$port）"), r[0])
            assertEquals("サーバー lobby（このサーバー）", r[1])
        } finally {
            lobby.stop(); main.stop()
        }
    }

    @Test
    fun relaySendsZipToMain() {
        val port = ServerSocket(0).use { it.localPort }
        val main = wiki(port = port).also { it.start() }
        val lobby = relay(port, "lobby").also { it.start() }
        val minigame = relay(port, "minigame").also { it.start() }
        try {
            val info = lobby.putDownload("Test/pack.zip", zipFile("relay"))
            assertEquals("lobby", info.server)
            assertEquals(sha1(zip("relay")), info.sha1)
            assertEquals("https://wiki.example.com/dl/lobby/Test/pack.zip?v=" + info.sha1.take(12), info.url)
            // すぐにメインで配れる（メインの置き場では lobby のフォルダー）
            assertEquals(info.sha1, assertNotNull(main.downloadStore().get("lobby/Test/pack.zip")).sha1)
            assertNull(main.getDownload("Test/pack.zip"), "メイン自身の zip とは別")
            assertEquals(info, lobby.getDownload("Test/pack.zip"))
            // 中継のサーバーが作った一時的な URL で、メインから落とせる
            val url = lobby.downloadUrl("Test/pack.zip", 1, java.time.Duration.ofMinutes(5))
            assertTrue(url.startsWith("https://wiki.example.com/dl/lobby/Test/pack.zip?t="), url)
            val http = java.net.http.HttpClient.newHttpClient()
            fun fetch(u: String) = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(u.replace("https://wiki.example.com", "http://127.0.0.1:$port"))).build(),
                java.net.http.HttpResponse.BodyHandlers.ofByteArray())
            val got = fetch(url)
            assertEquals(200, got.statusCode())
            assertContentEquals(zip("relay"), got.body())
            assertEquals(403, fetch(url).statusCode(), "1 回まで")

            // 別のサーバーが同じ名前で送っても、上書きしない
            val other = minigame.putDownload("Test/pack.zip", zipFile("minigame"))
            assertNotEquals(info.sha1, other.sha1)
            assertEquals(info.sha1, lobby.getDownload("Test/pack.zip")!!.sha1)
            assertEquals(listOf("lobby", "minigame"), main.listDownloads().map { it.server })

            val notZip = Files.createTempFile("x", ".zip").also { Files.writeString(it, "hello") }
            assertFailsWith<IllegalArgumentException> { lobby.putDownload("Test/pack.zip", notZip) }
            assertEquals(info.sha1, lobby.getDownload("Test/pack.zip")!!.sha1, "断られたら前の版が残る")

            assertTrue(lobby.deleteDownload("Test/pack.zip"))
            assertNull(main.downloadStore().get("lobby/Test/pack.zip"))
            assertNotNull(main.downloadStore().get("minigame/Test/pack.zip"), "ほかのサーバーの zip は消さない")

            // 中継のサーバーが出したプレイヤー用の URL で落とされたら、中継のプラグインに数秒で届く（ほかのサーバーには届かない）
            minigame.putDownload("Test/pack.zip", zipFile("minigame2"))
            val events = java.util.concurrent.LinkedBlockingQueue<com.eastcompany.eastsub.plugWiki.api.DownloadEvent>()
            val lobbyGot = java.util.concurrent.LinkedBlockingQueue<com.eastcompany.eastsub.plugWiki.api.DownloadEvent>()
            minigame.addDownloadListener { events.add(it) }
            lobby.addDownloadListener { lobbyGot.add(it) }
            val player = java.util.UUID.randomUUID()
            val pu = minigame.downloadUrl("Test/pack.zip", 1, java.time.Duration.ofMinutes(5), player)
            assertEquals(200, fetch(pu).statusCode())
            val e = assertNotNull(events.poll(10, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(player, e.player)
            assertEquals("minigame", e.server)
            assertEquals(sha1(zip("minigame2")), e.sha1)
            assertTrue(e.completed)
            assertNull(lobbyGot.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS), "ほかのサーバーには届かない")
            assertTrue(relay(port, "x", key = "wrong").let { r ->
                runCatching { r.putDownload("Test/pack.zip", zipFile("x")) }.exceptionOrNull() is IllegalStateException
            }, "キーが違えば断られる")
        } finally {
            lobby.stop(); minigame.stop(); main.stop()
        }
    }

    /** 同じ server-id のサーバーが 2 つあると、印が行き来するので分かる。再起動（印が 1 回変わるだけ）では知らせない */
    @Test
    fun detectsDuplicateServerId() {
        val w = wiki()
        w.noteServer("lobby", "A")
        w.noteServer("lobby", "B") // 再起動
        w.noteServer("lobby", "B")
        assertTrue(w.duplicateServerIds().isEmpty())
        w.noteServer("lobby", "A") // 前の印に戻った → 2 つある
        assertEquals(setOf("lobby"), w.duplicateServerIds())

        val port = ServerSocket(0).use { it.localPort }
        val main = wiki(port = port).also { it.start() }
        val a = relay(port, "lobby").also { it.start() }
        val b = relay(port, "lobby").also { it.start() }
        try {
            a.putDownload("Test/pack.zip", zipFile("a"))
            b.putDownload("Test/pack.zip", zipFile("b"))
            assertTrue(main.duplicateServerIds().isEmpty())
            a.putDownload("Test/pack.zip", zipFile("a2"))
            assertEquals(setOf("lobby"), main.duplicateServerIds())
        } finally {
            a.stop(); b.stop(); main.stop()
        }
    }

    /** Web サーバーを起動できなかった（ポートが使用中）なら、URL を配らない。そのポートで答えている別の Wiki に行って 404 になるので */
    @Test
    fun noUrlsWhenWebServerFailed() {
        ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")).use { busy ->
            val w = wiki(port = busy.localPort)
            w.start()
            try {
                assertTrue(w.webFailed)
                val f = Files.createTempFile("pack", ".zip").also { Files.write(it, zip("a")) }
                assertFailsWith<IllegalStateException> { w.putDownload("P/pack.zip", f) }
                assertNull(w.downloadUrl("P/pack.zip", 3, java.time.Duration.ofMinutes(5)))
                assertNull(w.getDownload("P/pack.zip"))
                // 編集のリンクも出さない
                val link = w.issueEditLink("Steve")
                assertFalse(link.ok)
                assertNull(link.url)
            } finally {
                w.stop()
            }
        }
    }
}
