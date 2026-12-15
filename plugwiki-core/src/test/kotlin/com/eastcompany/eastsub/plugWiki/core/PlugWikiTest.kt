package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PagePathsTest {
    @Test
    fun valid() {
        assertEquals("shop/weapons", PagePaths.normalize("/shop/weapons/"))
        assertEquals("サンプル/ショップ", PagePaths.normalize("サンプル/ショップ"))
    }

    @Test
    fun invalid() {
        listOf("", "/", "../x", "a/../b", "a//b", "a:b", "a\\b", "a.", "a/ b").forEach {
            assertNull(PagePaths.normalize(it), "should reject: '$it'")
        }
    }

    @Test
    fun urlRoundTrip() {
        val url = PagePaths.urlPath("サンプル/ショップ 1")
        assertEquals("サンプル/ショップ 1", PagePaths.fromUrlPath(url))
        assertEquals("/", PagePaths.urlPath(PagePaths.INDEX))
    }
}

class MarkdownRendererTest {
    private val renderer = MarkdownRenderer(allowHtml = false, pageExists = { it == "ある" })

    @Test
    fun wikiLinks() {
        val html = renderer.render("[[ある]] と [[表示>ない]] と [[外部>https://example.com/a]]").html
        assertContains(html, """<a href="/pages/%E3%81%82%E3%82%8B">ある</a>""")
        assertContains(html, """class="missing"""")
        assertContains(html, ">表示</a>")
        assertContains(html, """href="https://example.com/a">外部</a>""")
    }

    @Test
    fun wikiLinkInCodeIsLiteral() {
        val html = renderer.render("`[[ある]]`").html
        assertContains(html, "<code>[[ある]]</code>")
    }

    @Test
    fun titleAndTable() {
        val r = renderer.render("# タイトル\n\n| a | b |\n|--|--|\n| 1 | 2 |\n")
        assertEquals("タイトル", r.title)
        assertContains(r.html, "<table>")
        assertFalse(r.html.contains("<h1"))
    }

    @Test
    fun tableOfContents() {
        val html = renderer.render("# T\n\n#contents\n\n## 武器\n\n### 剣\n\n## 防具\n").html
        assertContains(html, """<ul class="toc">""")
        assertContains(html, "<a href=\"#h1\">武器</a>\n<ul>")
        assertContains(html, """<a href="#h2">剣</a>""")
        assertContains(html, """<h2 id="h1">武器</h2>""")
        assertContains(html, """<h2 id="h3">防具</h2>""")
        assertFalse(html.contains("#contents"))
    }

    @Test
    fun region() {
        val md = "- [[ある]]\n#region(建物)\n- 中1\n- 中2\n#endregion\n\n後ろ\n\n```\n#region\n```\n"
        val html = renderer.render(md, takeTitle = false).html
        assertContains(html, """<details class="region"><summary>建物</summary>""")
        assertContains(html, "<li>中2</li>\n</ul>\n</details>")
        assertContains(html, "<p>後ろ</p>")
        assertContains(html, "<code>#region\n</code>") // コードブロック内はそのまま
        assertFalse(html.contains("#endregion"))
    }

    @Test
    fun htmlIsEscapedByDefault() {
        assertFalse(renderer.render("<script>alert(1)</script>").html.contains("<script>"))
    }

    @Test
    fun extractTitle() {
        assertEquals("ショップ", MarkdownRenderer.extractTitle("\n# ショップ\n本文"))
        assertNull(MarkdownRenderer.extractTitle("本文だけ"))
    }
}

class ServerTest {
    private fun newWiki(): PlugWikiCore {
        val dir = Files.createTempDirectory("plugwiki-test")
        return PlugWikiCore(WikiConfig(pagesDir = dir, apiKey = "secret"), NOPLogger.NOP_LOGGER)
    }

    @Test
    fun pagesAndApi() = testApplication {
        val wiki = newWiki()
        application { wikiModule(wiki) }

        // 存在しないページ
        assertEquals(HttpStatusCode.NotFound, client.get("/pages/ショップ").status)

        // キーなし・間違ったキーは拒否
        assertEquals(HttpStatusCode.Unauthorized, client.put("/api/pages/ショップ") { setBody("x") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.put("/api/pages/ショップ") { bearerAuth("nope"); setBody("x") }.status)

        // 作成 → 表示
        val created = client.put("/api/pages/ショップ") {
            bearerAuth("secret")
            contentType(ContentType.Text.Plain)
            setBody("# 武器ショップ\n\n| 品 | 値段 |\n|--|--|\n| 剣 | 100 |\n")
        }
        assertEquals(HttpStatusCode.Created, created.status)
        val page = client.get("/pages/%E3%82%B7%E3%83%A7%E3%83%83%E3%83%97").bodyAsText()
        assertContains(page, "<h1 class=\"page-name\">武器ショップ</h1>")
        assertContains(page, "<td>剣</td>")
        assertContains(page, "最近更新されたページ")

        // 上書き
        assertEquals(HttpStatusCode.NoContent, client.put("/api/pages/ショップ") { bearerAuth("secret"); setBody("# 更新") }.status)
        assertEquals("# 更新", client.get("/api/pages/ショップ").bodyAsText())

        // 一覧
        assertContains(client.get("/api/pages").bodyAsText(), "\"path\":\"ショップ\"")
        assertContains(client.get("/list").bodyAsText(), "ショップ")

        // フォルダの外には書けない
        val traversal = client.put("/api/pages/..%2F..%2Fevil") { bearerAuth("secret"); setBody("x") }
        assertEquals(HttpStatusCode.BadRequest, traversal.status)

        // 削除
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/pages/ショップ") { bearerAuth("secret") }.status)
        assertNull(wiki.getPage("ショップ"))
    }

    @Test
    fun defaultPagesAndTxtFiles() = testApplication {
        val wiki = newWiki()
        // start() は Web サーバーを立てるので、初期ページだけ直接入れる
        DefaultPages.install(PageStore(wiki.config.pagesDir))
        Files.writeString(wiki.config.pagesDir.resolve("手書き.txt"), "# 手で置いたページ\n本文")
        application { wikiModule(wiki) }

        val top = client.get("/").bodyAsText()
        assertContains(top, "トップページ")
        assertContains(top, "記法ガイド") // 左メニュー
        assertContains(client.get("/static/wiki.css").bodyAsText(), "#container")
        assertContains(client.get("/pages/手書き").bodyAsText(), "手で置いたページ")
        assertNotNull(wiki.listPages().find { it.path == "サンプル/ショップ" })
        assertNotNull(wiki.listPages().find { it.path == "開発者向け/AI に編集を頼む" })
        assertContains(client.get("/pages/開発者向け/プラグインから使う").bodyAsText(), "new PlugWikiClient(this")
        assertTrue(wiki.listPages().none { it.path == PagePaths.MENU })
    }
}
