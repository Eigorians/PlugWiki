package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.get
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

    private fun config(perMinute: Int = 10, port: Int = 8080) =
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-dl").resolve("pages"), apiKey = "key", mcEmoji = false,
            port = port, host = "127.0.0.1", publicUrl = "https://wiki.example.com", downloadLimitPerMinute = perMinute, serverId = "main")

    private fun wiki(perMinute: Int = 10, port: Int = 8080) = PlugWikiCore(config(perMinute, port), log)

    private fun relay(port: Int, serverId: String, key: String = "key") =
        RelayWiki("http://127.0.0.1:$port", key, log, publicUrl = "https://wiki.example.com", serverId = serverId)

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
    fun servesWithLimit() = testApplication {
        val w = wiki(perMinute = 2)
        val info = w.putDownload("Test/pack.zip", zipFile("v1"))
        application { wikiModule(w) }

        val res = client.get("/dl/main/Test/pack.zip?v=" + info.sha1.take(12))
        assertEquals(HttpStatusCode.OK, res.status)
        assertEquals("application/zip", res.headers[HttpHeaders.ContentType])
        assertEquals("\"${info.sha1}\"", res.headers[HttpHeaders.ETag])
        assertContentEquals(zip("v1"), res.readRawBytes())

        assertEquals(HttpStatusCode.OK, client.get("/dl/main/Test/pack.zip").status)
        assertEquals(HttpStatusCode.TooManyRequests, client.get("/dl/main/Test/pack.zip").status, "1 分に 2 回まで")
        assertEquals(HttpStatusCode.NotFound, client.get("/dl/main/Test/none.zip").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/dl/Test/pack.zip").status, "サーバー ID の無い URL")
        assertEquals(HttpStatusCode.NotFound, client.get("/dl/..%2Fpages%2Findex.md").status)

        // 管理用の API は API キーが要る
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/downloads").status)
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
}
