package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 荒らしの編集を、人ごとにまとめて戻す */
class RevertTest {
    private fun wiki() = PlugWikiCore(
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-revert").resolve("pages"), apiKey = "key", port = 8080, host = "127.0.0.1", mcEmoji = false),
        NOPLogger.NOP_LOGGER,
    )

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private fun at(min: Long) = t0.plus(Duration.ofMinutes(min))

    @Test
    fun revertsOnlyWhatIsSafe() {
        val w = wiki()
        // 普通のページ: Steve が書き、荒らしが 2 回書き換えた → Steve の版に戻る
        w.write("ルール", "# ルール\n\n仲良く", Source.HUMAN, "Steve", at(0))
        w.write("ルール", "# ルール\n\nあらし1", Source.HUMAN, "Troll", at(60))
        w.write("ルール", "# ルール\n\nあらし2", Source.HUMAN, "Troll", at(61))
        // 荒らしが作ったページ → 消す
        w.write("宣伝", "# 宣伝\n\nspam", Source.HUMAN, "Troll", at(62))
        // 荒らしの後に Alex が直した → 戻さない
        w.write("Q&A", "# Q&A\n\nはじめ", Source.HUMAN, "Steve", at(0))
        w.write("Q&A", "# Q&A\n\nあらし", Source.HUMAN, "Troll", at(63))
        w.write("Q&A", "# Q&A\n\nAlex が直した", Source.HUMAN, "Alex", at(64))
        // プラグインの説明ページを荒らした → プラグインの版に戻り、「人の編集あり」も外れる
        w.publishPage("Shop", "# Shop\n\nプラグインの説明")
        w.write("Shop", "# Shop\n\nあらし", Source.HUMAN, "Troll", at(65))
        // 時間より前の編集は対象外
        w.write("古い", "# 古い\n\n前の荒らし", Source.HUMAN, "Troll", at(-600))

        val since = at(30)
        val preview = w.revertPlayer("troll", since, "Admin", apply = false, now = at(70))
        assertTrue(preview.ok)
        val byPath = preview.items.associateBy { it.path }
        assertEquals(PlugWikiCore.RevertAction.RESTORE, byPath["ルール"]!!.action)
        assertEquals(PlugWikiCore.RevertAction.DELETE, byPath["宣伝"]!!.action)
        assertEquals(PlugWikiCore.RevertAction.SKIP, byPath["Q&A"]!!.action)
        assertContains(byPath["Q&A"]!!.reason, "Alex")
        assertEquals(PlugWikiCore.RevertAction.RESTORE, byPath["Shop"]!!.action)
        assertNull(byPath["古い"])
        // 確認だけなら何も変わらない
        assertContains(w.getPage("ルール")!!, "あらし2")

        val done = w.revertPlayer("Troll", since, "Admin", apply = true, now = at(70))
        assertTrue(done.ok, done.message)
        assertContains(w.getPage("ルール")!!, "仲良く")
        assertNull(w.getPage("宣伝"))
        assertContains(w.getPage("Q&A")!!, "Alex が直した")
        assertContains(w.getPage("Shop")!!, "プラグインの説明")
        assertNull(w.meta("Shop")!!.humanEdit)
        assertContains(w.getPage("古い")!!, "前の荒らし")
        // 戻した操作も記録に残る
        val last = w.meta("ルール")!!.history.last()
        assertEquals("Admin", last.by)
        assertContains(last.note, "Troll さんの編集をまとめて戻した")
        // もう一度やっても、戻すものは無い（自分の編集の後に Admin が書いたので）
        assertFalse(w.revertPlayer("Troll", since, "Admin", apply = false).items.any { it.action == PlugWikiCore.RevertAction.RESTORE })
    }

    @Test
    fun nothingFound() {
        val w = wiki()
        w.write("A", "# A", Source.HUMAN, "Steve")
        assertFalse(w.revertPlayer("Nobody", Instant.EPOCH, "Admin", apply = false).ok)
    }

    @Test
    fun relayApi() = testApplication {
        val w = wiki()
        w.write("A", "# A\n\nもと", Source.HUMAN, "Steve", Instant.now().minus(Duration.ofHours(3)))
        w.write("A", "# A\n\nあらし", Source.HUMAN, "Troll")
        application { wikiModule(w) }
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/revert") { setBody("""{"player":"Troll","by":"Admin"}""") }.status)
        val preview = client.post("/api/revert") { header(HttpHeaders.Authorization, "Bearer key"); setBody("""{"player":"Troll","hours":1,"by":"Admin"}""") }.bodyAsText()
        assertContains(preview, "\"action\":\"RESTORE\"")
        assertContains(w.getPage("A")!!, "あらし")
        client.post("/api/revert") { header(HttpHeaders.Authorization, "Bearer key"); setBody("""{"player":"Troll","hours":1,"by":"Admin","apply":true}""") }
        assertContains(w.getPage("A")!!, "もと")
        val r = RevertJson.decode(kotlinx.serialization.json.Json.parseToJsonElement(preview).jsonObject())
        assertEquals("A", r.items.single().path)
    }

    private fun kotlinx.serialization.json.JsonElement.jsonObject() = (this as kotlinx.serialization.json.JsonObject)
}
