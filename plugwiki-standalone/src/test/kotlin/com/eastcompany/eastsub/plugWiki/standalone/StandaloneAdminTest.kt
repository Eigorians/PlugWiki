package com.eastcompany.eastsub.plugWiki.standalone

import com.eastcompany.eastsub.plugWiki.core.PlugWikiCore
import com.eastcompany.eastsub.plugWiki.core.WikiConfig
import com.sun.net.httpserver.HttpServer
import org.slf4j.helpers.NOPLogger
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StandaloneAdminTest {
    private val log = NOPLogger.NOP_LOGGER
    private val dir: Path = Files.createTempDirectory("plugwiki-standalone")
    private var server: HttpServer? = null

    @AfterTest
    fun stop() {
        server?.stop(0)
    }

    private fun jarBytes(title: String, version: String): ByteArray {
        val m = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes[Attributes.Name.IMPLEMENTATION_TITLE] = title
            mainAttributes[Attributes.Name.IMPLEMENTATION_VERSION] = version
        }
        val out = ByteArrayOutputStream()
        JarOutputStream(out, m).use { }
        return out.toByteArray()
    }

    private fun sha256(b: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b))

    /** GitHub の代わり。/repos/x/y/releases/latest と、jar のダウンロード */
    private fun fakeGitHub(tag: String, asset: ByteArray?, digest: String?): String {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${s.address.port}"
        s.createContext("/repos/a-server-dev/PlugWiki/releases/latest") { ex ->
            val assets = if (asset == null) "[]" else
                """[{"name":"PlugWiki.jar","browser_download_url":"$base/other"},
                   {"name":"PlugWiki-Standalone.jar","browser_download_url":"$base/dl/PlugWiki-Standalone.jar"${digest?.let { ""","digest":"$it"""" } ?: ""}}]"""
            val body = """{"tag_name":"$tag","assets":$assets}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
        s.createContext("/dl/PlugWiki-Standalone.jar") { ex ->
            ex.sendResponseHeaders(200, asset!!.size.toLong()); ex.responseBody.use { it.write(asset) }
        }
        s.start()
        server = s
        return base
    }

    private class Exits {
        val latch = CountDownLatch(1)
        var code = -1
        fun exit(c: Int) { code = c; latch.countDown() }
    }

    private fun admin(
        apiBase: String = "http://127.0.0.1:9",
        jar: Path? = null,
        version: String = "1.2.2",
        supervised: Boolean = true,
        exits: Exits = Exits(),
        reload: () -> WikiConfig = { throw IllegalArgumentException("x") },
        uptime: Long = 10 * 60_000L,
    ): StandaloneAdmin {
        val wiki = PlugWikiCore(WikiConfig(pagesDir = dir.resolve("pages"), apiKey = "key", mcEmoji = false), log)
        return StandaloneAdmin(
            wiki, log, reload,
            settings = { if (supervised) mapOf("INVOCATION_ID" to "abc") else emptyMap() },
            jar = jar, version = version, apiBase = apiBase, exit = exits::exit, exitDelayMillis = 10, uptimeMillis = { uptime },
        )
    }

    private fun currentJar(version: String = "1.2.2"): Path =
        dir.resolve("PlugWiki-Standalone.jar").also { Files.write(it, jarBytes("PlugWiki-Standalone", version)) }

    @Test
    fun updateAndRollback() {
        val jar = currentJar()
        val before = Files.readAllBytes(jar)
        val next = jarBytes("PlugWiki-Standalone", "1.2.3")
        val base = fakeGitHub("v1.2.3", next, "sha256:" + sha256(next))
        val exits = Exits()
        val a = admin(base, jar, exits = exits)

        assertTrue(a.status().any { it.contains("最新のリリース: v1.2.3") })
        val lines = a.update()
        assertTrue(lines[0].contains("v1.2.2 → v1.2.3"), lines[0])
        assertContentEquals(next, Files.readAllBytes(jar))
        assertContentEquals(before, Files.readAllBytes(StandaloneAdmin.oldJar(jar)))
        assertFalse(Files.exists(dir.resolve("PlugWiki-Standalone.jar.new")))
        assertTrue(exits.latch.await(5, TimeUnit.SECONDS))
        assertEquals(StandaloneAdmin.EXIT_RESTART, exits.code)
        assertFailsWith<IllegalStateException>("止めている途中は断る") { a.restart() }

        // 起動し直したつもりで、1.2.3 から戻す
        val exits2 = Exits()
        val b = admin(base, jar, version = "1.2.3", exits = exits2)
        assertTrue(b.status().any { it.contains("前の版 v1.2.2") })
        assertTrue(b.rollback()[0].contains("v1.2.3 → v1.2.2"))
        assertContentEquals(before, Files.readAllBytes(jar))
        assertContentEquals(next, Files.readAllBytes(StandaloneAdmin.oldJar(jar)), "もう一度 rollback すると戻れる")
        assertTrue(exits2.latch.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun refusesBadDownloads() {
        val jar = currentJar()
        val before = Files.readAllBytes(jar)
        val next = jarBytes("PlugWiki-Standalone", "1.2.3")

        // ハッシュが合わない
        var base = fakeGitHub("v1.2.3", next, "sha256:" + "0".repeat(64))
        assertTrue(assertFailsWith<IllegalStateException> { admin(base, jar).update() }.message!!.contains("SHA-256"))
        stop()
        // GitHub がハッシュを出していない
        base = fakeGitHub("v1.2.3", next, null)
        assertTrue(assertFailsWith<IllegalStateException> { admin(base, jar).update() }.message!!.contains("ハッシュ"))
        stop()
        // PlugWiki-Standalone の jar ではない
        val other = jarBytes("Something", "1.2.3")
        base = fakeGitHub("v1.2.3", other, "sha256:" + sha256(other))
        assertTrue(assertFailsWith<IllegalStateException> { admin(base, jar).update() }.message!!.contains("jar ではありません"))
        stop()
        // リリースに jar が無い
        base = fakeGitHub("v1.2.3", null, null)
        assertTrue(assertFailsWith<IllegalStateException> { admin(base, jar).update() }.message!!.contains("ありません"))

        assertContentEquals(before, Files.readAllBytes(jar), "断ったときは何も替えない")
        assertFalse(Files.exists(StandaloneAdmin.oldJar(jar)))
        assertFalse(Files.exists(dir.resolve("PlugWiki-Standalone.jar.new")))
    }

    @Test
    fun alreadyLatestAndNotSupervised() {
        val jar = currentJar("1.2.3")
        val next = jarBytes("PlugWiki-Standalone", "1.2.3")
        val base = fakeGitHub("v1.2.3", next, "sha256:" + sha256(next))
        val exits = Exits()
        assertTrue(admin(base, jar, version = "1.2.3", exits = exits).update()[0].startsWith("もう最新です"))
        assertEquals(-1, exits.code, "最新なら止めない")

        val unsupervised = admin(base, jar, version = "1.2.3", supervised = false)
        assertTrue(assertFailsWith<IllegalStateException> { unsupervised.restart() }.message!!.contains("systemd"))
        assertTrue(unsupervised.status().any { it.contains("使えません") })
        assertTrue(assertFailsWith<IllegalStateException> { admin(base, jar = null).update() }.message!!.contains("1 つの jar"))
        assertTrue(assertFailsWith<IllegalStateException> { admin(base, jar).rollback() }.message!!.contains("前の版"))
        assertTrue(assertFailsWith<IllegalStateException> { admin(base, jar).reload() }.message!!.contains("間違い"))
        assertTrue(assertFailsWith<IllegalStateException> { admin(base, jar, uptime = 5_000).restart() }.message!!.contains("起動したばかり"))
    }

    @Test
    fun versions() {
        assertTrue(StandaloneAdmin.isNewer("1.2.10", "1.2.9"))
        assertTrue(StandaloneAdmin.isNewer("1.3", "1.2.9"))
        assertFalse(StandaloneAdmin.isNewer("1.2.2", "1.2.2"))
        assertFalse(StandaloneAdmin.isNewer("1.2.1", "1.2.2"))
        assertTrue(StandaloneAdmin.isNewer("1.2.2", "dev"))
        assertEquals("1 日 2 時間 3 分", StandaloneAdmin.uptime(((24 + 2) * 60 + 3) * 60_000L))
        assertEquals("5 分", StandaloneAdmin.uptime(5 * 60_000L))
    }

    @Test
    fun configFile() {
        val file = dir.resolve("plugwiki.properties")
        StandaloneConfig.writeTemplate(file)
        assertTrue(Files.readString(file).contains("#PLUGWIKI_PORT=8080"))
        Files.writeString(file, Files.readString(file) + "PLUGWIKI_PORT=9000\nPLUGWIKI_TITLE=日本語のタイトル\n")
        val env = mapOf("PLUGWIKI_PORT" to "8081", "PLUGWIKI_SERVER_ID" to "wiki", "PATH" to "x")
        val v = StandaloneConfig.values(env, file)
        assertEquals("9000", v["PLUGWIKI_PORT"], "ファイルが勝つ")
        assertEquals("wiki", v["PLUGWIKI_SERVER_ID"])
        assertFalse(v.containsKey("PATH"))
        val c = StandaloneConfig.toWikiConfig(v, "k")
        assertEquals(9000, c.port)
        assertEquals("日本語のタイトル", c.title)

        StandaloneConfig.saveApiKey(file, "abc")
        StandaloneConfig.saveApiKey(file, "def")
        assertEquals("def", StandaloneConfig.values(emptyMap(), file)["PLUGWIKI_API_KEY"])
        assertEquals(1, Files.readAllLines(file).count { it.startsWith("PLUGWIKI_API_KEY=") })

        assertFailsWith<IllegalArgumentException> { StandaloneConfig.toWikiConfig(mapOf("PLUGWIKI_PORT" to "abc"), "k") }
        assertFailsWith<IllegalArgumentException> { StandaloneConfig.toWikiConfig(mapOf("PLUGWIKI_SERVER_ID" to "../x"), "k") }
    }
}
