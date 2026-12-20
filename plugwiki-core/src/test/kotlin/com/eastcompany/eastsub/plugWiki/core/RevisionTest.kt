package com.eastcompany.eastsub.plugWiki.core

import io.ktor.http.HttpHeaders
import io.ktor.client.request.header
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 編集記録から前の版を見る・戻す */
class RevisionTest {
    private fun wiki(dir: Path = Files.createTempDirectory("plugwiki-rev")) = PlugWikiCore(
        WikiConfig(pagesDir = dir, apiKey = "key", port = 8080, host = "127.0.0.1", mcEmoji = false),
        NOPLogger.NOP_LOGGER,
    )

    private fun humanEdit(w: PlugWikiCore, path: String, text: String, by: String = "Steve") {
        val base = w.getPage(path)?.let(PageMetaStore::hash)
        assertTrue(w.saveEdit(path, text, base, by).ok)
    }

    private fun revs(w: PlugWikiCore, path: String) = w.meta(path)!!.history.mapNotNull { it.rev }

    @Test
    fun everyChangeKeepsItsText() {
        val w = wiki()
        w.publishPage("P/説明", "# 説明\n版1")
        humanEdit(w, "P/説明", "# 説明\n人の版")
        humanEdit(w, "P/説明", "# 説明\n荒らし", by = "Bad")

        val ids = revs(w, "P/説明")
        assertEquals(listOf("# 説明\n版1", "# 説明\n人の版", "# 説明\n荒らし"), ids.map { w.revision("P/説明", it) })
        // 同じ本文の編集は版を増やさない
        humanEdit(w, "P/説明", "# 説明\n荒らし", by = "Bad")
        assertEquals(3, revs(w, "P/説明").size)
    }

    @Test
    fun textBeforeTrackingIsKept() {
        val dir = Files.createTempDirectory("plugwiki-rev")
        dir.resolve("手書き.md").writeText("# 手書き\nファイルで置いた")
        val w = wiki(dir)
        humanEdit(w, "手書き", "# 手書き\n直した")
        val h = w.meta("手書き")!!.history
        assertEquals("それまでの版", h[0].note)
        assertEquals("# 手書き\nファイルで置いた", w.revision("手書き", h[0].rev!!))
        assertEquals("# 手書き\n直した", w.revision("手書き", h[1].rev!!))
    }

    @Test
    fun oldRevisionsArePruned() {
        val dir = Files.createTempDirectory("plugwiki-rev")
        val w = wiki(dir)
        repeat(PageMetaStore.MAX_HISTORY + 5) { i -> w.write("P/a", "# a\n$i", Source.HUMAN, "Steve", Instant.ofEpochMilli(1_000_000L + i)) }
        val kept = revs(w, "P/a")
        assertEquals(PageMetaStore.MAX_HISTORY, kept.size)
        val files = dir.resolve(".plugwiki/history/P/a").listDirectoryEntries("*.rev.gz").map { it.fileName.toString().removeSuffix(".rev.gz") }.toSet()
        assertEquals(kept.toSet(), files)
        // 記録に無い版は引けない
        assertNull(w.revision("P/a", "1000000-" + PageMetaStore.hash("# a\n0")))
    }

    /** 版は圧縮して置く。前の版の PlugWiki が置いた、圧縮していない .rev も読めて、要らなくなれば消える */
    @Test
    fun revisionsAreCompressedAndOldFilesStillWork() {
        val dir = Files.createTempDirectory("plugwiki-rev")
        val store = RevisionStore(dir)
        val text = "# 長い本文\n" + "同じような文がくり返されるページです。\n".repeat(200)
        val id = store.save("P/a", text, Instant.ofEpochMilli(1_000L))
        val gz = dir.resolve(".plugwiki/history/P/a/$id.rev.gz")
        assertTrue(Files.size(gz) * 5 < text.toByteArray().size, "圧縮されている: ${Files.size(gz)} バイト")
        assertEquals(text, store.read("P/a", id))

        // 前の版の PlugWiki が置いた .rev
        val oldId = "500-" + PageMetaStore.hash("# 古い")
        Files.writeString(dir.resolve(".plugwiki/history/P/a/$oldId.rev"), "# 古い")
        assertEquals("# 古い", store.read("P/a", oldId))
        // 同じ版をもう一度保存しても、.rev があれば作り直さない
        store.save("P/a", "# 古い", Instant.ofEpochMilli(500L))
        assertFalse(Files.exists(dir.resolve(".plugwiki/history/P/a/$oldId.rev.gz")))
        store.prune("P/a", setOf(id))
        assertNull(store.read("P/a", oldId))
        assertEquals(text, store.read("P/a", id))
    }

    @Test
    fun livePagesHaveNoRevisions() {
        val w = wiki()
        w.putPage("P/live", "# live\n1")
        w.putPage("P/live", "# live\n2")
        assertTrue(revs(w, "P/live").isEmpty())
    }

    @Test
    fun revisionsGoAwayWithThePage() {
        val dir = Files.createTempDirectory("plugwiki-rev")
        val w = wiki(dir)
        w.write("P/a", "# a\n1", Source.HUMAN, "Steve")
        w.write("P/a/sub", "# sub\n1", Source.HUMAN, "Steve")
        w.deletePage("P/a")
        assertTrue(dir.resolve(".plugwiki/history/P/a").listDirectoryEntries("*.rev*").isEmpty())
        assertEquals(1, dir.resolve(".plugwiki/history/P/a/sub").listDirectoryEntries("*.rev*").size)
        // ページを置く場所の外は指せない
        assertNull(RevisionStore(dir).read("../x", "1-" + "0".repeat(24)))
    }

    @Test
    fun lineDiff() {
        val d = LineDiff.diff("a\nb\nc\nd", "a\nB\nc\nd\ne")!!
        assertEquals(
            listOf("  a", "- b", "+ B", "  c", "  d", "+ e"),
            d.map { (if (it.kind == LineDiff.Kind.SAME) "  " else if (it.kind == LineDiff.Kind.REMOVED) "- " else "+ ") + it.text },
        )
        assertNull(LineDiff.diff("x\n".repeat(3000), "y\n".repeat(3000), maxCells = 1000))
    }

    @Test
    fun webShowsAndRestores() = testApplication {
        val w = wiki()
        w.write("P/a", "# a\n元の文", Source.HUMAN, "Steve")
        w.write("P/a", "# a\n荒らし", Source.HUMAN, "Bad")
        application { wikiModule(w) }
        val (old, now) = revs(w, "P/a")

        val history = client.get("/history/P/a").bodyAsText()
        assertContains(history, "/history/P/a?rev=$old")
        assertContains(history, "（今の版）")

        val view = client.get("/history/P/a?rev=$old").bodyAsText()
        assertContains(view, "この版に戻す")
        assertContains(view, "<span class=\"del\">- 元の文")
        assertContains(view, "<span class=\"ins\">+ 荒らし")
        assertFalse(client.get("/history/P/a?rev=$now").bodyAsText().contains("この版に戻す"))
        assertEquals(HttpStatusCode.NotFound, client.get("/history/P/a?rev=1-" + "0".repeat(24)).status)

        // 戻すは、その版の本文を入れた編集画面（保存すると戻る）
        val editor = client.get("/edit/P/a?rev=$old") { header(HttpHeaders.Cookie, w.sessionCookie()) }.bodyAsText()
        assertContains(editor, "前の版")
        assertContains(editor, "元の文")
        assertNotNull(w.getPage("P/a")).also { assertContains(it, "荒らし") }
    }
}
