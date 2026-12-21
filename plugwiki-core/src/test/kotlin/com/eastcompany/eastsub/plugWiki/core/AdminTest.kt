package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** /api/admin/...（独立サーバーの管理）と、中継モードからの /plugwiki remote */
class AdminTest {
    private val log = NOPLogger.NOP_LOGGER

    private class FakeAdmin : RemoteAdmin {
        val calls = mutableListOf<String>()
        override fun status() = listOf("status ok").also { calls += "status" }
        override fun reload() = listOf("reloaded").also { calls += "reload" }
        override fun restart() = listOf("restarting").also { calls += "restart" }
        override fun update(): List<String> { calls += "update"; throw IllegalStateException("もう最新です") }
        override fun rollback() = listOf("rolled back").also { calls += "rollback" }
    }

    private fun config(port: Int = 8080) = WikiConfig(
        pagesDir = Files.createTempDirectory("plugwiki-admin").resolve("pages"), apiKey = "key", mcEmoji = false,
        port = port, host = "127.0.0.1",
    )

    @Test
    fun adminRoutes() = testApplication {
        val w = PlugWikiCore(config(), log)
        val admin = FakeAdmin()
        application { wikiModule(w) }
        val auth = "Bearer key"

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/admin/status").status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/admin/restart").status)

        // Paper / Velocity の中の Wiki には管理が付いていない
        val none = client.get("/api/admin/status") { header(HttpHeaders.Authorization, auth) }
        assertEquals(HttpStatusCode.NotFound, none.status)
        assertTrue(none.bodyAsText().contains("/plugwiki reload"))

        w.remoteAdmin = admin
        val status = client.get("/api/admin/status") { header(HttpHeaders.Authorization, auth) }
        assertEquals(HttpStatusCode.OK, status.status)
        assertEquals("""{"ok":true,"lines":["status ok"]}""", status.bodyAsText())
        assertEquals(HttpStatusCode.NotFound, client.post("/api/admin/unknown") { header(HttpHeaders.Authorization, auth) }.status)
        assertEquals(HttpStatusCode.NotFound, client.post("/api/admin/status") { header(HttpHeaders.Authorization, auth) }.status)

        assertEquals(HttpStatusCode.OK, client.post("/api/admin/reload") { header(HttpHeaders.Authorization, auth) }.status)
        assertEquals(HttpStatusCode.OK, client.post("/api/admin/reload") { header(HttpHeaders.Authorization, auth) }.status, "reload は止めないので続けてよい")

        // できないときは 409 で理由を返す
        val update = client.post("/api/admin/update") { header(HttpHeaders.Authorization, auth) }
        assertEquals(HttpStatusCode.Conflict, update.status)
        assertEquals("""{"ok":false,"lines":["もう最新です"]}""", update.bodyAsText())
        assertEquals(HttpStatusCode.OK, client.post("/api/admin/restart") { header(HttpHeaders.Authorization, auth) }.status)
        assertEquals(listOf("status", "reload", "reload", "update", "restart"), admin.calls)
    }

    @Test
    fun remoteFromRelay() {
        val port = ServerSocket(0).use { it.localPort }
        val main = PlugWikiCore(config(port), log).also { it.start() }
        val lobby = PlugWikiNode(
            WikiConfig(mode = WikiConfig.Mode.RELAY, relayUrl = "http://127.0.0.1:$port", apiKey = "key",
                pagesDir = Files.createTempDirectory("plugwiki-admin-relay"), mcEmoji = false),
            log,
        ).also { it.start() }
        val wrongKey = PlugWikiNode(
            WikiConfig(mode = WikiConfig.Mode.RELAY, relayUrl = "http://127.0.0.1:$port", apiKey = "wrong",
                pagesDir = Files.createTempDirectory("plugwiki-admin-relay2"), mcEmoji = false),
            log,
        ).also { it.start() }
        val self = PlugWikiNode(config(ServerSocket(0).use { it.localPort }), log).also { it.start() }
        try {
            // メインが Paper の中の Wiki なら、そう案内する
            val notStandalone = lobby.remoteReport("status")
            assertFalse(notStandalone.single().ok)
            assertEquals(RemoteAdmin.NOT_STANDALONE, notStandalone.single().text)

            main.remoteAdmin = FakeAdmin()
            assertEquals(listOf("status ok"), lobby.remoteReport("status").map { it.text })
            assertEquals(listOf("restarting"), lobby.remoteReport("restart").map { it.text })
            val latest = lobby.remoteReport("update").single()
            assertFalse(latest.ok)
            assertEquals("もう最新です", latest.text)
            assertTrue(wrongKey.remoteReport("status").single().text.contains("api-key"))
            assertTrue(lobby.remoteReport("format").single().text.startsWith("使い方"))
            // このサーバー自身がメインの Wiki
            assertTrue(self.remoteReport("status").single().text.startsWith("このサーバーがメインの Wiki です"))
        } finally {
            lobby.stop(); wrongKey.stop(); self.stop(); main.stop()
        }
    }
}
