package com.eastcompany.eastsub.plugWiki.core

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** 行の先頭が `//` の行は、編集画面でだけ見えるコメント（ページには出ない） */
class CommentTest {
    private val r = MarkdownRenderer(allowHtml = false, pageExists = { true }, emojiExists = { false })

    @Test
    fun commentLinesAreHidden() {
        val out = r.render(
            """
            // メモ: このページは月末に直す
            # 遊び方

            はじめに
            // ここは表示しない
            つづき

            | A | B |
            |:--|:--|
            | 1 | 2 |
            // 表の途中のメモ
            | 3 | 4 |
            """.trimIndent(),
        )
        assertEquals("遊び方", out.title)
        assertFalse("メモ" in out.html, out.html)
        assertFalse("表示しない" in out.html, out.html)
        assertContains(out.html, "はじめに")
        assertContains(out.html, "つづき")
        // 表は途切れずに 1 つのまま
        assertEquals(1, Regex("<table").findAll(out.html).count(), out.html)
        assertContains(out.html, ">3</td>")
    }

    @Test
    fun codeAndUrlsAreKept() {
        val out = r.render(
            """
            # T

            ```java
            // Java のコメント
            int a = 1;
            ```

                // 字下げしたコードのコメント

            見る: https://example.com//path と //途中の斜線
            """.trimIndent(),
        )
        assertContains(out.html, "// Java のコメント")
        assertContains(out.html, "// 字下げしたコードのコメント")
        assertContains(out.html, "//途中の斜線")
        assertContains(out.html, "example.com//path")
    }

    @Test
    fun titleSkipsComments() {
        assertEquals("遊び方", MarkdownRenderer.extractTitle("// メモ\n\n# 遊び方\n本文"))
    }
}
