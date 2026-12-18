package com.eastcompany.eastsub.plugWiki.core

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

class ColorsTest {
    private val r = MarkdownRenderer(allowHtml = false, pageExists = { true }, emojiExists = { it == "diamond" })
    private fun html(md: String) = r.render(md, takeTitle = false).html

    @Test
    fun textColor() {
        assertContains(html("前 &color(red){赤} 後"), """前 <span style="color:red">赤</span> 後""")
        assertContains(html("&color(,#fff3c4){背景}"), """<span style="background-color:#fff3c4">背景</span>""")
        assertContains(html("&color(blue,yellow){両方}"), """<span style="color:blue;background-color:yellow">両方</span>""")
        // 中に太字や絵文字があってもよい
        val inner = html("&color(red){**太** :diamond: と}です")
        assertContains(inner, """<span style="color:red"><strong>太</strong> <img""")
        assertContains(inner, """ と</span>です""")
        // 1 行に 2 つ
        assertContains(html("&color(red){a}と&color(blue){b}"), """<span style="color:red">a</span>と<span style="color:blue">b</span>""")
    }

    @Test
    fun unsafeOrUnclosedStaysText() {
        assertFalse(html("&color(red;background:url(x)){a}").contains("style="))
        assertFalse(html("&color(red;x:y){a}").contains("style="))
        assertContains(html("&color(red;x:y){a}"), "<p>a</p>")
        assertContains(html("&color(red){閉じない"), "&amp;color(red){閉じない")
        assertContains(html("`&color(red){コード}`"), "<code>&amp;color(red){コード}</code>")
    }

    @Test
    fun cellColors() {
        val out = html("| a | b |\n|--|--|\n| BGCOLOR(#ffe0e0):COLOR(red):x | COLOR(blue):y |\n| BGCOLOR(bad value):z | w |")
        assertContains(out, """<td style="color:red;background-color:#ffe0e0">x</td>""")
        assertContains(out, """<td style="color:blue">y</td>""")
        assertContains(out, "<td>z</td>")
    }
}
