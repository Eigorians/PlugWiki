package com.eastcompany.eastsub.plugWiki.core

import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImageTest {
    private val log = NOPLogger.NOP_LOGGER

    private fun png(tag: Int): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(16) { tag.toByte() }

    private fun wiki(port: Int = 8080) = PlugWikiCore(
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-img").resolve("pages"), apiKey = "key", port = port, host = "127.0.0.1",
            publicUrl = "https://wiki.example.com", mcEmoji = false),
        log,
    )

    @Test
    fun sizeSyntax() {
        val r = MarkdownRenderer(allowHtml = false, pageExists = { false }, emojiExists = { it == "apple" })
        val html = r.render(
            "![ボール|200](/files/a.png) ![半分|50%](/files/b.png) ![枠|200x100](/files/c.png) ![そのまま](/files/d.png) " +
                "![だめ|abc](/files/e.png) :apple:",
            takeTitle = false,
        ).html
        assertContains(html, "alt=\"ボール\"")
        assertContains(html, "style=\"width:200px\"")
        assertContains(html, "style=\"width:50%\"")
        assertContains(html, "style=\"width:200px;height:100px\"")
        assertContains(html, "alt=\"だめ|abc\"")
        assertEquals(5, Regex("data-img=\"").findAll(html).count(), "絵文字には番号を付けない")
        assertFalse(html.contains("ボール|200"))
        assertNull(ImageSize.parse("x|0"))
        assertNull(ImageSize.parse("x|150%"))
        assertEquals(ImageSize("x", 30, true, null), ImageSize.parse("x | 30 %"))
    }

    @Test
    fun inboxIsPerPlayerAndExpires() {
        val dir = Files.createTempDirectory("plugwiki-inbox")
        val inbox = ImageInbox(dir, 1024, ttl = Duration.ofHours(1), maxPerPlayer = 2)
        val t = Instant.parse("2026-12-18T00:00:00Z")
        val a = inbox.add(png(1), "Steve", "ボール 赤", "u", t)
        assertEquals("ボール_赤", a.name)
        assertTrue(Files.exists(dir.resolve("Steve").resolve("ボール_赤.png")))
        assertEquals("/inbox/Steve/%E3%83%9C%E3%83%BC%E3%83%AB_%E8%B5%A4.png", a.url)
        // 同じ人が同じ名前で入れたら置き換え
        inbox.add(png(2), "Steve", "ボール 赤", "u", t.plusSeconds(1))
        assertEquals(1, inbox.list(t).size)
        assertContentEquals(png(2), inbox.read(inbox.get("Steve/ボール_赤.png", t)!!))
        inbox.add(png(3), "Steve", "2枚目", "u", t)
        assertContains(runCatching { inbox.add(png(4), "Steve", "3枚目", "u", t) }.exceptionOrNull()!!.message!!, "2 枚まで")
        inbox.add(png(4), "Alex", "ボール 赤", "u", t) // 別の人なら同じ名前でもよい
        assertContains(runCatching { inbox.add("x".toByteArray(), "Alex", "x", "u", t) }.exceptionOrNull()!!.message!!, "画像ではありません")
        assertContains(runCatching { inbox.add(png(1), "Alex", "../..", "u", t) }.exceptionOrNull()!!.message!!, "名前")
        // 再起動しても残る
        assertEquals(3, ImageInbox(dir, 1024, ttl = Duration.ofHours(1)).list(t).size)
        // 期限が来たら消える
        assertEquals(0, inbox.list(t.plus(Duration.ofHours(2))).size)
        assertFalse(Files.exists(dir.resolve("Steve").resolve("ボール_赤.png")))
    }

    @Test
    fun applyStoresInboxImagesAsPageFiles() {
        val w = wiki()
        w.inbox().add(png(1), "Steve", "ボール", ImageInbox.PASTED)
        val entry = w.inbox().list().single()

        // 同じ名前の別の画像がページに既にあれば、番号を付けて分ける
        w.putFile("P/a/ボール.png", png(9))
        val text = "# a\n![ボール|200](${entry.url}) と ![もう一度](${entry.url})"
        val applied = w.saveEdit("P/a", text, null, "Steve")
        assertTrue(applied.ok, applied.message)
        val page = w.getPage("P/a")!!
        val fileUrl = PagePaths.fileUrlPath("P/a/ボール_2.png")
        assertEquals("# a\n![ボール|200]($fileUrl) と ![もう一度]($fileUrl)", page)
        assertContentEquals(png(1), w.fileStore().read("P/a/ボール_2.png"))
        assertContentEquals(png(9), w.fileStore().read("P/a/ボール.png"), "元のファイルは変えない")

        // 消えた一時画像を使った本文は保存しない
        val failed = w.saveEdit("P/b", "# b\n![x](/inbox/Steve/%E7%84%A1%E3%81%84.png)", null, "Steve")
        assertFalse(failed.ok)
        assertContains(failed.message, "消えています")
        assertNull(w.getPage("P/b"))
    }

    @Test
    fun editorAndInboxApi() {
        testApplication {
            val w = wiki()
            application { wikiModule(w) }
            w.inbox().add(png(1), "Steve", "赤", "test")
            w.inbox().add(png(2), "Alex", "青", "test")

            val img = client.get("/inbox/Steve/%E8%B5%A4.png")
            assertEquals(HttpStatusCode.OK, img.status)
            assertContentEquals(png(1), img.readRawBytes())
            assertEquals(HttpStatusCode.NotFound, client.get("/inbox/Steve/..%2F..%2Findex.json").status)
            assertEquals(HttpStatusCode.NotFound, client.get("/inbox/index.json").status)

            val cookie = w.sessionCookie("Steve")
            val editor = client.get("/edit/P/x") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
            assertContains(editor, "/static/editor.js")
            assertFalse(editor.contains("image-picker"), "ゲームから入れた画像を選ぶ画面は無い")
            assertEquals(HttpStatusCode.NotFound, client.get("/api/inbox").status)
            assertContains(editor, "id=\"editor-preview\"")
            assertEquals(HttpStatusCode.OK, client.get("/static/editor.js").status)

            val preview = client.submitForm("/api/preview", parameters { append("text", "# 題\n![赤|120](/inbox/Steve/%E8%B5%A4.png)\n<b>x</b>") }) {
                header(HttpHeaders.Cookie, cookie)
            }.bodyAsText()
            assertContains(preview, "<h1 class=\"page-name\" data-line=\"0\">題</h1>")
            assertContains(preview, "data-img=\"0\"")
            assertContains(preview, "width:120px")
            assertFalse(preview.contains("<b>x</b>"))

            // 置き場に無い画像を使った本文は保存させない
            val bad = client.submitForm("/edit/P/x", parameters {
                append("base", "new"); append("text", "# x\n![x](/inbox/Steve/%E7%84%A1.png)")
            }) { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
            assertContains(bad, "見つかりません")
            client.submitForm("/edit/P/x", parameters {
                append("base", "new"); append("text", "# x\n![赤](/inbox/Steve/%E8%B5%A4.png)")
            }) { header(HttpHeaders.Cookie, cookie) }
            assertContains(assertNotNull(w.getPage("P/x")), "/files/")
        }
    }
}
