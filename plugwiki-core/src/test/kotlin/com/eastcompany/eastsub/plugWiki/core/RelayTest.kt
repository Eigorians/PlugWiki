package com.eastcompany.eastsub.plugWiki.core

import org.slf4j.helpers.NOPLogger
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RelayTest {
    private val log = NOPLogger.NOP_LOGGER
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1)

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private fun main(port: Int, dir: java.nio.file.Path = Files.createTempDirectory("plugwiki-main")) =
        PlugWikiCore(WikiConfig(pagesDir = dir, apiKey = "main-key", port = port, host = "127.0.0.1", mcEmoji = false), log)

    private fun waitUntil(what: () -> Boolean) {
        repeat(100) { if (what()) return; Thread.sleep(50) }
        throw AssertionError("時間内に終わりませんでした")
    }

    @Test
    fun relaysToMain() {
        val port = freePort()
        val main = main(port).also { it.start() }
        val relay = RelayWiki("http://127.0.0.1:$port/", "main-key", log, retrySeconds = 1).also { it.start() }
        try {
            relay.putPage("ショップ/ロビー", "# ロビーのショップ\n\n:diamond: 100")
            relay.putFile("ショップ/coin.png", png)
            waitUntil { relay.pendingCount == 0 }
            assertEquals("# ロビーのショップ\n\n:diamond: 100", main.getPage("ショップ/ロビー"))
            assertTrue("ショップ/coin.png" in main.listFiles())
            // 読み取りはメインに問い合わせる
            assertEquals("# ロビーのショップ\n\n:diamond: 100", relay.getPage("ショップ/ロビー"))
            assertTrue(relay.listPages().any { it.path == "ショップ/ロビー" && it.title == "ロビーのショップ" })
            assertEquals("http://127.0.0.1:$port/pages/%E3%82%B7%E3%83%A7%E3%83%83%E3%83%97/%E3%83%AD%E3%83%93%E3%83%BC", relay.pageUrl("ショップ/ロビー"))

            relay.deletePage("ショップ/ロビー")
            waitUntil { relay.pendingCount == 0 }
            assertNull(main.getPage("ショップ/ロビー"))
        } finally {
            relay.stop(); main.stop()
        }
    }

    @Test
    fun wrongKeyKeepsPending() {
        val port = freePort()
        val main = main(port).also { it.start() }
        val relay = RelayWiki("http://127.0.0.1:$port", "wrong", log, retrySeconds = 1).also { it.start() }
        try {
            relay.putPage("a", "x")
            waitUntil { relay.lastError != null }
            assertEquals(1, relay.pendingCount)
            assertNull(main.getPage("a"))
            assertTrue(relay.lastError!!.contains("401"))
        } finally {
            relay.stop(); main.stop()
        }
    }

    @Test
    fun resendsWhenMainComesBackAndKeepsLatest() {
        val port = freePort()
        val dir = Files.createTempDirectory("plugwiki-main")
        val relay = RelayWiki("http://127.0.0.1:$port", "main-key", log, retrySeconds = 1).also { it.start() }
        try {
            relay.putPage("ランキング", "1回目")
            relay.putPage("ランキング", "2回目") // 溜まっている間は最新だけ残す
            waitUntil { relay.lastError != null }
            assertEquals(1, relay.pendingCount)
            assertEquals("2回目", relay.getPage("ランキング")) // まだ送れていない最新の内容

            val main = main(port, dir).also { it.start() }
            try {
                waitUntil { relay.pendingCount == 0 }
                assertEquals("2回目", main.getPage("ランキング"))
                assertNull(relay.lastError)
            } finally {
                main.stop()
            }
        } finally {
            relay.stop()
        }
    }

    @Test
    fun nodeSwitchesMode() {
        val port = freePort()
        val main = main(port).also { it.start() }
        val node = PlugWikiNode(
            WikiConfig(mode = WikiConfig.Mode.RELAY, relayUrl = "http://127.0.0.1:$port", apiKey = "main-key",
                pagesDir = Files.createTempDirectory("plugwiki-relay"), mcEmoji = false),
            log,
        )
        node.start()
        try {
            node.putPage("中継", "ok")
            waitUntil { main.getPage("中継") != null }
            assertNotNull(node.relay)
            assertTrue(node.statusLine().startsWith("中継モード"))
            assertEquals("http://127.0.0.1:$port", node.publicBaseUrl)
        } finally {
            node.stop(); main.stop()
        }
    }

    /** 同じマシンなら送り先は localhost、プレイヤーに見せるリンクは public-url */
    @Test
    fun linksUsePublicUrl() {
        val port = freePort()
        val main = main(port).also { it.start() }
        val node = PlugWikiNode(
            WikiConfig(mode = WikiConfig.Mode.RELAY, relayUrl = "http://127.0.0.1:$port", apiKey = "main-key",
                publicUrl = "https://wiki.example.com/", pagesDir = Files.createTempDirectory("plugwiki-relay"), mcEmoji = false),
            log,
        )
        node.start()
        try {
            node.putPage("中継2", "ok")
            waitUntil { main.getPage("中継2") != null }
            assertEquals("https://wiki.example.com", node.publicBaseUrl)
            assertTrue(node.pageUrl("中継2").startsWith("https://wiki.example.com/pages/"))
            assertTrue(node.fileUrl("a.png").startsWith("https://wiki.example.com/files/"))
            assertTrue(node.statusLine().contains("http://127.0.0.1:$port"))
        } finally {
            node.stop(); main.stop()
        }
    }
}
