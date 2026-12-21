package com.eastcompany.eastsub.plugWiki.core

import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 編集画面のプレビュー：かたまりに元の本文の行（data-line）を付け、カーソルのある所を追いかけられるようにする */
class PreviewLineTest {
    private fun wiki() = PlugWikiCore(
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-lines"), apiKey = "key", port = 8080, host = "127.0.0.1", mcEmoji = false),
        NOPLogger.NOP_LOGGER,
    )

    /** 印の付いたタグ → 行。タグ名と行の組を出てきた順に */
    private fun marks(html: String): List<Pair<String, Int>> =
        Regex("""<(\w+)[^>]*?\sdata-line="(\d+)"""").findAll(html).map { it.groupValues[1] to it.groupValues[2].toInt() }.toList()

    @Test
    fun linesFollowTheSource() {
        val w = wiki()
        w.putPage("_parts/表", "# 部品\n\n一行目\n\n二行目\n\n三行目")
        val text = listOf(
            "# 題", //            0
            "", //                1
            "// コメント", //      2（消える）
            "段落", //            3
            "", //                4
            "#region(開く)", //    5
            "中の段落", //         6
            "#endregion", //      7
            "#part(表)", //       8
            "- いち", //           9
            "- に", //            10
            "", //                11
            "| a | b |", //       12
            "|--|--|", //         13
            "| 1 | 2 |", //       14
            "", //                15
            "```inventory 箱 1", // 16
            "```", //             17
            "## 見出し", //        18
        ).joinToString("\n")
        val r = w.renderText(text, "S", lineMarks = true)
        assertEquals(0, r.titleLine)
        val m = marks(r.html)
        assertTrue("p" to 3 in m, m.toString())
        assertTrue("details" to 5 in m, m.toString())
        assertTrue("p" to 6 in m, m.toString())
        // 部品は #part の行。中身の段落も同じ行
        assertTrue("div" to 8 in m, m.toString())
        assertFalse(m.any { it.second in 1..2 || it.second == 15 }, m.toString())
        assertTrue("li" to 9 in m && "li" to 10 in m, m.toString())
        assertTrue("tr" to 12 in m && "tr" to 14 in m, m.toString())
        assertTrue("div" to 16 in m, m.toString())
        assertTrue("h2" to 18 in m, m.toString())
    }

    @Test
    fun noMarksOnPages() {
        val w = wiki()
        assertFalse(w.renderText("# 題\n\n段落").html.contains("data-line"))
    }
}
