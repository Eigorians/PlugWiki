package com.eastcompany.eastsub.plugWiki.core

import io.ktor.http.HttpHeaders
import io.ktor.client.request.header
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 部品（#part）：プラグインが最新に保つ、Web では編集できない部分 */
class PartsTest {
    private fun wiki() = PlugWikiCore(
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-parts"), apiKey = "key", port = 8080, host = "127.0.0.1", mcEmoji = false),
        NOPLogger.NOP_LOGGER,
    )

    @Test
    fun candidates() {
        assertEquals(
            listOf("SmartChat/遊び方/_parts/表", "SmartChat/_parts/表", "_parts/表"),
            PagePaths.partCandidates("SmartChat/遊び方", "表"),
        )
        assertEquals(listOf("SmartChat/_parts/表"), PagePaths.partCandidates("commands/SmartChat/sc", "SmartChat/表"))
        assertEquals(listOf("_parts/表"), PagePaths.partCandidates(PagePaths.INDEX, "表"))
        assertTrue(PagePaths.isPart("SmartChat/_parts/表"))
        assertTrue(PagePaths.isSpecial("SmartChat/_parts/表"))
        assertFalse(PagePaths.isPart("SmartChat/表"))
    }

    @Test
    fun expandFindsNearestAndSkipsCode() {
        val pages = mapOf(
            "S/_parts/表" to "# 部品の題\n\n| a | b |\n|--|--|\n| 1 | 2 |",
            "S/子/_parts/表" to "近い方",
        )
        val out = Parts.expand("前\n#part(表)\n```\n#part(表)\n```\n#part(無い)\n後", "S/子") { pages[it] }
        assertContains(out, "近い方")
        assertFalse(out.contains("| a | b |"))
        assertContains(out, "```\n#part(表)\n```") // コードブロックの中はそのまま
        assertContains(out, "部品「無い」はまだありません")
        assertFalse(Parts.expand("#part(S/表)", "x") { pages[it] }.contains("# 部品の題")) // 部品の見出しは入れない
    }

    @Test
    fun partIsFramedAndGuiUsesPageList() {
        val w = wiki()
        w.putPage("S/_parts/設定画面", "```inventory チェスト 1段 「設定」\ndiamond#1「範囲」 | emerald#2\n```")
        w.write("S", "# S\n\n説明の文。\n\n#part(S/設定画面)\n\n1. 範囲の **説明**\n2. 二つ目\n\n後ろの文。", Source.HUMAN, "Steve")
        val html = w.renderPage("S")!!.html
        assertContains(html, """<div class="wiki-part" data-part="S/_parts/設定画面">""")
        assertContains(html, "プラグインが自動で更新")
        // 部品の GUI と、ページに書いた番号付きリストがつながる
        assertContains(html, """<ol class="inv-desc">""")
        assertContains(html, """<li id="inv1-1" data-n="1" data-inv="inv1">範囲の <strong>説明</strong></li>""")
        assertContains(html, "後ろの文。")
        // 説明のリストは人が直せる部分なので、部品の枠の外に出す
        val dom = org.jsoup.Jsoup.parse(html)
        assertEquals(1, dom.select(".inv-desc").size)
        assertTrue(dom.select(".wiki-part .inv-desc").isEmpty())
        assertEquals(1, dom.select(".wiki-part .inv").size)

        // 部品はいつもプラグインの内容になり、ページを書き直さなくても表示が変わる
        w.putPage("S/_parts/設定画面", "```inventory チェスト 1段 「設定」\ngold_ingot#1「新しいボタン」\n```")
        assertContains(w.renderPage("S")!!.html, "新しいボタン")
    }

    @Test
    fun partsAreHiddenAndNotEditable() {
        val w = wiki()
        w.putPage("S/_parts/表", "| a |\n|--|\n| 1 |")
        w.write("S", "# S\n#part(表)", Source.HUMAN, "Steve")
        assertTrue(w.listPages().none { it.path.contains("_parts") })
        assertNotNull(w.notEditableReason("S/_parts/表"))
        // 部品の名前（_ を含む）が Markdown の記号に化けない
        w.putPage("S/_parts/a_b_c", "中身 ABC")
        w.write("T", "# T\n#part(S/a_b_c)", Source.HUMAN, "Steve")
        assertContains(w.renderPage("T")!!.html, "data-part=\"S/_parts/a_b_c\"")
        assertContains(w.renderPage("T")!!.html, "中身 ABC")
    }

    @Test
    fun summaryIsReadAndHidden() {
        val text = "---\nsummary: カーディーラーの品揃え\n---\n| a |\n|--|\n| 1 |"
        assertEquals("カーディーラーの品揃え", Parts.summary(text))
        assertEquals("短い説明", Parts.summary("---\r\n概要：短い説明\r\n---\r\n本文"))
        assertEquals(null, Parts.summary("| a |"))
        assertEquals("KeizaiPlugin/在庫", Parts.refOf("KeizaiPlugin/_parts/在庫"))
        assertEquals("在庫", Parts.refOf("_parts/在庫"))
        val w = wiki()
        w.putPage("S/_parts/表", text)
        w.write("S", "# S\n#part(表)", Source.HUMAN, "Steve")
        val html = w.renderPage("S")!!.html
        assertFalse(html.contains("summary"))
        assertFalse(html.contains("---"))
        assertContains(html, "<table>")
    }

    @Test
    fun partsListGroupedByPlugin() = testApplication {
        val w = wiki()
        w.putPage("KeizaiPlugin/_parts/カーディーラー", "---\nsummary: 車の品揃え\n---\n表")
        w.putPage("KeizaiPlugin/_parts/バイク屋", "表")
        w.putPage("SmartChat/_parts/設定画面", "---\nsummary: /sc の画面\n---\nGUI")
        w.write("KeizaiPlugin", "# K\n#part(KeizaiPlugin/カーディーラー)", Source.HUMAN, "Steve")
        val parts = w.listParts("KeizaiPlugin")
        assertEquals(listOf("KeizaiPlugin", "KeizaiPlugin", "SmartChat"), parts.map { it.group })
        val car = parts.first { it.name == "カーディーラー" }
        assertEquals("KeizaiPlugin/カーディーラー", car.ref)
        assertEquals("車の品揃え", car.summary)
        assertTrue(car.used)
        assertFalse(parts.first { it.name == "バイク屋" }.used)
        application { wikiModule(w) }
        val json = client.get("/api/parts?path=KeizaiPlugin").bodyAsText()
        assertContains(json, "\"ref\":\"SmartChat/設定画面\"")
        assertContains(json, "\"summary\":\"/sc の画面\"")
    }

    @Test
    fun unusedParts() {
        val w = wiki()
        w.putPage("S/_parts/使う", "x")
        w.putPage("S/_parts/使わない", "y")
        w.write("S", "# S\n#part(使う)", Source.HUMAN, "Steve")
        assertEquals(listOf("S/_parts/使わない"), w.unusedParts())
    }

    @Test
    fun webShowsPartsAndUnused() = testApplication {
        val w = wiki()
        w.putPage("S/_parts/表", "| a |\n|--|\n| 1 |")
        w.putPage("S/_parts/余り", "z")
        w.write("S", "# S\n#part(表)", Source.HUMAN, "Steve")
        application { wikiModule(w) }
        assertContains(client.get("/pages/S").bodyAsText(), "wiki-part")
        val list = client.get("/list").bodyAsText()
        assertContains(list, "どのページでも使われていない部品が 1 個あります")
        assertContains(list, "⚠ どのページでも使われていません")
        assertContains(list, "#part(S/余り)")
        assertFalse(list.contains(">S/_parts/表<"))
        // 編集画面のプレビューは、ページの場所から部品を探す
        assertContains(client.get("/edit/S") { header(HttpHeaders.Cookie, w.sessionCookie()) }.bodyAsText(), "data-path=\"S\"")
    }
}
