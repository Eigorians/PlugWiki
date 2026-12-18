package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditTest {
    private val log = NOPLogger.NOP_LOGGER

    private fun wiki(port: Int = 8080) = PlugWikiCore(
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-edit"), apiKey = "key", port = port, host = "127.0.0.1",
            publicUrl = "https://wiki.example.com", mcEmoji = false),
        log,
    )

    /** 下書きを作ってゲーム内で反映した、のと同じことをする */
    private fun humanEdit(w: PlugWikiCore, path: String, text: String, by: String = "Steve"): PlugWikiCore.ApplyResult {
        val base = w.getPage(path)?.let(PageMetaStore::hash)
        val draft = w.drafts.create(path, text, base, "client")
        return w.applyDraft(draft.code, by)
    }

    @Test
    fun humanEditWinsUntilPluginCatchesUp() {
        val w = wiki()
        w.publishPage("P/説明", "# 説明\n版1")
        assertEquals(Source.RESOURCE, w.meta("P/説明")!!.kind)

        assertTrue(humanEdit(w, "P/説明", "# 説明\n人が直した").ok)
        assertEquals("Steve", w.meta("P/説明")!!.humanEdit!!.by)

        // プラグインの新しい版は、人の編集を優先して反映しない
        assertEquals(PlugWikiCore.WriteResult.KEPT_HUMAN_EDIT, w.write("P/説明", "# 説明\n版2", Source.RESOURCE, null))
        assertEquals("# 説明\n人が直した", w.getPage("P/説明"))
        assertEquals("# 説明\n版2", w.meta("P/説明")!!.pluginPending)
        assertEquals(listOf("P/説明"), w.humanEdits("P").map { it.first })
        assertTrue(w.humanEdits("Q").isEmpty())

        // 人の編集を取り込んだ版（改行コードと末尾の違いは無視）が届くと、取り込み済みになる
        w.publishPage("P/説明", "# 説明\r\n人が直した\n\n")
        assertNull(w.meta("P/説明")!!.humanEdit)
        assertTrue(w.humanEdits().isEmpty())

        // そこからはまたプラグインの内容で更新される
        w.publishPage("P/説明", "# 説明\n版3")
        assertEquals("# 説明\n版3", w.getPage("P/説明"))
        val notes = w.meta("P/説明")!!.history.map { it.note }
        assertTrue(notes.any { it.contains("取り込んだ") }, notes.toString())
    }

    /** パターン 1: AI が作成 → 人が編集 → AI が人の編集を取り込み、さらに変更して出す */
    @Test
    fun aiMergesHumanEditWithMark() {
        val w = wiki()
        val t0 = java.time.Instant.parse("2026-12-18T00:00:00Z")
        w.write("P/m", "# m\nAI の版1", Source.RESOURCE, null, t0)
        w.write("P/m", "# m\nAI の版1\n人の追記", Source.HUMAN, "Steve", t0.plusSeconds(3600))
        val at = w.meta("P/m")!!.humanEdit!!.at

        // 印が無い版（読まずにビルドし直しただけ）は反映しない（パターン 2 と同じ）
        assertEquals(PlugWikiCore.WriteResult.KEPT_HUMAN_EDIT, w.write("P/m", "# m\nAI の版1", Source.RESOURCE, null, t0.plusSeconds(7200)))
        // 人の編集より前の日時の印も反映しない
        val oldMark = MergeMark.line(at.minusSeconds(1))
        assertEquals(PlugWikiCore.WriteResult.KEPT_HUMAN_EDIT, w.write("P/m", "$oldMark\n# m\nAI の版2", Source.RESOURCE, null))
        assertContains(w.getPage("P/m")!!, "人の追記")

        // 人の編集の日時の印があれば、取り込んだうえでの変更（AI の版2）を反映する。AI が秒より細かい部分を落としても通る
        val mark = "<!-- plugwiki: ${at.toString().replace(Regex("\\.\\d+"), "")} の人の編集まで取り込み済み -->"
        assertEquals(PlugWikiCore.WriteResult.WRITTEN,
            w.write("P/m", "$mark\n# m\nAI の版1\n人の追記\nAI の版2", Source.RESOURCE, null, t0.plusSeconds(10800)))
        val page = w.getPage("P/m")!!
        assertEquals("# m\nAI の版1\n人の追記\nAI の版2", page)
        assertFalse(page.contains("plugwiki:"), "印はページに残さない")
        assertNull(w.meta("P/m")!!.humanEdit)
        assertTrue(w.meta("P/m")!!.history.last().note.contains("Steve さんの編集"))

        // 取り込んだあと、また人が編集したら、古い印のままの版では上書きしない
        w.write("P/m", "# m\n人がまた直した", Source.HUMAN, "Alex", t0.plusSeconds(14400))
        assertEquals(PlugWikiCore.WriteResult.KEPT_HUMAN_EDIT,
            w.write("P/m", "$mark\n# m\nAI の版3", Source.RESOURCE, null, t0.plusSeconds(18000)))
        assertEquals("# m\n人がまた直した", w.getPage("P/m"))
        // 印がいくつあっても一番新しい日時で判断
        val newMark = MergeMark.line(w.meta("P/m")!!.humanEdit!!.at)
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("P/m", "$mark\n$newMark\n# m\nAI の版4", Source.RESOURCE, null))
        assertEquals("# m\nAI の版4", w.getPage("P/m"))
    }

    /** 人の編集が無いときの印は、ただ取り除かれる */
    @Test
    fun markIsStrippedWithoutHumanEdit() {
        val w = wiki()
        w.publishPage("P/s", "<!-- plugwiki: 2026-01-01T00:00:00Z の人の編集まで取り込み済み -->\n# s\n本文")
        assertEquals("# s\n本文", w.getPage("P/s"))
        val (body, at) = MergeMark.parse("  <!--plugwiki: 2026-01-01T00:00:00.123Z -->\r\n# a")
        assertEquals("# a", body)
        assertEquals(java.time.Instant.parse("2026-01-01T00:00:00Z"), at)
        assertNull(MergeMark.parse("<!-- plugwiki: 日付じゃない -->\n# a").second)
    }

    @Test
    fun livePagesAreNotEditable() {
        val w = wiki()
        w.putPage("P/ショップ", "# ショップ\nA")
        assertNotNull(w.notEditableReason("P/ショップ"))
        assertNotNull(w.notEditableReason("_menu"))
        assertNull(w.notEditableReason("自由なページ"))
        val draft = w.drafts.create("自由なページ", "# x", null, "c")
        // LIVE になったページへの下書きは反映しない
        val d2 = w.drafts.create("P/ショップ", "# 荒らし", w.getPage("P/ショップ")!!.let(PageMetaStore::hash), "c")
        assertFalse(w.applyDraft(d2.code, "Alex").ok)
        assertEquals("# ショップ\nA", w.getPage("P/ショップ"))
        assertTrue(w.applyDraft(draft.code.lowercase(), "Alex").ok) // 小文字で打っても通る
        // 同じ番号は 2 回使えない
        assertFalse(w.applyDraft(draft.code, "Alex").ok)
    }

    /** 同じ番号を同時に打っても、反映は 1 回だけ */
    @Test
    fun draftAppliesOnlyOnce() {
        val w = wiki()
        repeat(20) { i ->
            val draft = w.drafts.create("同時$i", "# x", null, "c$i")
            val results = (1..8).map { java.util.concurrent.CompletableFuture.supplyAsync { w.applyDraft(draft.code, "P$it") } }.map { it.join() }
            assertEquals(1, results.count { it.ok })
            assertEquals(1, w.meta("同時$i")!!.history.size)
        }
    }

    @Test
    fun draftConflictsWhenPageChanged() {
        val w = wiki()
        w.publishPage("P/a", "# a\n1")
        val draft = w.drafts.create("P/a", "# a\n人", PageMetaStore.hash("# a\n1"), "c")
        w.publishPage("P/a", "# a\n2") // 書いている間にプラグインが更新
        val r = w.applyDraft(draft.code, "Steve")
        assertFalse(r.ok)
        assertContains(r.message, "変更されました")
        assertEquals("# a\n2", w.getPage("P/a"))
    }

    @Test
    fun fileEditCountsAsHuman() {
        val w = wiki()
        w.publishPage("P/f", "# f\n1")
        val file = w.config.pagesDir.resolve("P/f.md")
        Files.writeString(file, "# f\n管理者が手で直した")
        assertEquals(PlugWikiCore.WriteResult.KEPT_HUMAN_EDIT, w.write("P/f", "# f\n2", Source.RESOURCE, null))
        assertEquals("ファイル", w.meta("P/f")!!.humanEdit!!.by)
        assertEquals("# f\n管理者が手で直した", w.getPage("P/f"))
    }

    @Test
    fun draftLimits() {
        val store = DraftStore(maxPerClient = 2)
        store.create("a", "x", null, "ip1")
        store.create("a", "y", null, "ip1") // 同じページの書き直しは前の下書きと入れ替え
        store.create("b", "x", null, "ip1")
        val e = runCatching { store.create("c", "x", null, "ip1") }.exceptionOrNull()
        assertTrue(e is IllegalStateException)
        store.create("c", "x", null, "ip2")
        // 期限切れは消える
        val old = DraftStore(ttl = java.time.Duration.ofMinutes(1))
        val d = old.create("a", "x", null, "c", java.time.Instant.now().minusSeconds(120))
        assertNull(old.get(d.code))
    }

    @Test
    fun metaSurvivesRestart() {
        val dir = Files.createTempDirectory("plugwiki-meta")
        val c = WikiConfig(pagesDir = dir, apiKey = "k", mcEmoji = false)
        val w1 = PlugWikiCore(c, log)
        w1.publishPage("P/r", "# r")
        humanEdit(w1, "P/r", "# r\n人")
        val w2 = PlugWikiCore(c, log)
        assertEquals("Steve", w2.meta("P/r")!!.humanEdit!!.by)
        assertEquals(PlugWikiCore.WriteResult.KEPT_HUMAN_EDIT, w2.write("P/r", "# r\nプラグイン", Source.RESOURCE, null))
    }

    @Test
    fun webEditorAndApi() = testApplication {
        val w = wiki()
        w.publishPage("P/説明", "# 説明\n本文")
        w.putPage("P/ショップ", "# ショップ")
        application { wikiModule(w) }

        // ページに編集リンクと表示
        val page = client.get("/pages/P/%E8%AA%AC%E6%98%8E").bodyAsText()
        assertContains(page, "プラグインの説明ページ")
        assertContains(page, "/edit/P/")
        val shop = client.get("/pages/P/%E3%82%B7%E3%83%A7%E3%83%83%E3%83%97").bodyAsText()
        assertContains(shop, "自動で更新するページ")
        assertFalse(shop.contains("/edit/P/"))
        assertEquals(HttpStatusCode.Forbidden, client.get("/edit/P/%E3%82%B7%E3%83%A7%E3%83%83%E3%83%97").status)

        // トップページも編集できる
        assertContains(client.get("/").bodyAsText(), "href=\"/edit/index\"")
        assertEquals(HttpStatusCode.OK, client.get("/edit/index").status)

        // 編集画面 → 下書き → 番号
        val editor = client.get("/edit/P/%E8%AA%AC%E6%98%8E").bodyAsText()
        assertContains(editor, "下書きを保存")
        val base = Regex("""name="base" value="([0-9a-f]+)"""").find(editor)!!.groupValues[1]
        val saved = client.submitForm("/edit/P/%E8%AA%AC%E6%98%8E", parameters {
            append("base", base); append("text", "# 説明\r\n人が書いた <script>alert(1)</script>")
        }).bodyAsText()
        val code = Regex("""/plugwiki apply ([A-Z0-9]{6})""").find(saved)!!.groupValues[1]
        assertFalse(saved.contains("<script>alert(1)"), "プレビューで HTML を出さない")
        assertEquals("# 説明\n本文", w.getPage("P/説明"), "保存しただけでは変わらない")

        // ゲーム内のコマンド（中継から）の代わりに API で反映
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/drafts/$code/apply") { setBody("""{"by":"x"}""") }.status)
        val applied = client.post("/api/drafts/$code/apply") {
            header("Authorization", "Bearer key"); setBody("""{"by":"Steve"}""")
        }.bodyAsText()
        assertContains(applied, "\"ok\":true")
        assertContains(w.getPage("P/説明")!!, "人が書いた")

        // AI 用の API
        val edits = client.get("/api/human-edits?root=P").bodyAsText()
        assertContains(edits, "\"path\":\"P/説明\"")
        assertContains(edits, "\"by\":\"Steve\"")
        assertContains(edits, "の人の編集まで取り込み済み -->")
        val history = client.get("/api/history/P/%E8%AA%AC%E6%98%8E").bodyAsText()
        assertContains(history, "\"kind\":\"resource\"")
        assertContains(client.get("/history/P/%E8%AA%AC%E6%98%8E").bodyAsText(), "Steve")

        // 中継から届いた説明ページは、人の編集を優先して 202
        val res = client.put("/api/pages/P/%E8%AA%AC%E6%98%8E") {
            header("Authorization", "Bearer key"); header(RelayWiki.SOURCE_HEADER, "resource"); setBody("# 説明\n版2")
        }
        assertEquals(HttpStatusCode.Accepted, res.status)
        assertContains(w.getPage("P/説明")!!, "人が書いた")
        // キーだけで書いた場合は人の編集（API）として残る
        client.put("/api/pages/%E8%87%AA%E7%94%B1") { header("Authorization", "Bearer key"); setBody("# 自由") }
        assertEquals(Source.HUMAN, w.meta("自由")!!.history.last().source)
    }

    @Test
    fun relayPublishAndApply() {
        val port = ServerSocket(0).use { it.localPort }
        val main = wiki(port).also { it.start() }
        val node = PlugWikiNode(
            WikiConfig(mode = WikiConfig.Mode.RELAY, relayUrl = "http://127.0.0.1:$port", apiKey = "key",
                pagesDir = Files.createTempDirectory("plugwiki-relay"), mcEmoji = false),
            log,
        )
        node.start()
        try {
            node.publishPage("R/説明", "# 説明\n1")
            repeat(100) { if (main.getPage("R/説明") != null) return@repeat; Thread.sleep(50) }
            assertEquals(Source.RESOURCE, main.meta("R/説明")!!.kind)

            val draft = main.drafts.create("R/説明", "# 説明\n人", PageMetaStore.hash("# 説明\n1"), "c")
            val r = node.applyDraft(draft.code, "Alex")
            assertTrue(r.ok, r.message)
            assertEquals("Alex", main.meta("R/説明")!!.humanEdit!!.by)
            assertFalse(node.applyDraft("ZZZZZZ", "Alex").ok)
        } finally {
            node.stop(); main.stop()
        }
    }
}
