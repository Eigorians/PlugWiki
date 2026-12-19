package com.eastcompany.eastsub.plugWiki.core

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** マイクラの書式記号（§b など） */
class McFormatTest {
    private val r = MarkdownRenderer(allowHtml = false, pageExists = { true })
    private fun html(md: String) = r.render(md, takeTitle = false).html

    @Test
    fun colorsInText() {
        assertContains(html("§bツインバスターライフル §7【分離】"), """<span style="color:#1a9fbf">ツインバスターライフル </span><span style="color:#777777">【分離】</span>""")
        // §f（白）は普通の文字色、記号は残らない
        assertEquals("<p>オフロードタイヤ</p>", html("§fオフロードタイヤ").trim())
        assertContains(html("§c§l危険§r です"), """<span style="color:#e03c3c"><strong>危険</strong></span> です""")
        assertContains(html("§x§f§f§0§0§0§0赤"), """<span style="color:#ff0000">赤</span>""")
        assertFalse(html("§k謎§n下線").contains("§"))
    }

    @Test
    fun tableCellsAndCode() {
        val out = html("| 商品 | 値段 |\n|--|--|\n| §dビームサーベル | 3,000 Pen |")
        assertContains(out, """<td><span style="color:#c040c0">ビームサーベル</span></td>""")
        // コードの中はそのまま
        assertContains(html("`§bそのまま`"), "<code>§bそのまま</code>")
    }

    @Test
    fun strippedFromGuiAndTitles() {
        val out = html("```inventory チェスト 1段 「§6ショップ」\ndiamond「§bツインバスターライフル」\n```")
        assertFalse(out.contains("§"))
        assertContains(out, "ツインバスターライフル")
        assertEquals("ショップ", MarkdownRenderer.extractTitle("# §6ショップ\n"))
        assertEquals("ショップ", r.render("# §6ショップ\n\n本文").title)
        // 色の付いた見出しも目次に出る
        val toc = html("#contents\n\n## §bビーム\n\n## &color(red){赤い}見出し")
        assertContains(toc, ">ビーム</a>")
        assertContains(toc, ">赤い見出し</a>")
    }
}
