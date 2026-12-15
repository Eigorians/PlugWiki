package com.eastcompany.eastsub.plugWiki.core

import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class PageStoreTest {
    @Test
    fun sameContentDoesNotTouchFile() {
        val store = PageStore(Files.createTempDirectory("plugwiki-store"))
        store.write("サッカー/更新履歴", "# 更新履歴\n")
        val file = store.find("サッカー/更新履歴")!!
        val old = FileTime.from(Instant.parse("2026-01-01T00:00:00Z"))
        Files.setLastModifiedTime(file, old)

        store.write("サッカー/更新履歴", "# 更新履歴\n") // 同じ中身（起動のたびに送られる）
        assertEquals(old, Files.getLastModifiedTime(file))

        store.write("サッカー/更新履歴", "# 更新履歴\n\n## 1.1.0\n")
        assertNotEquals(old, Files.getLastModifiedTime(store.find("サッカー/更新履歴")!!))
    }
}

class PageListTest {
    private val renderer = MarkdownRenderer(
        allowHtml = false,
        pageExists = { true },
        pagePaths = { listOf("index", "サッカー", "サッカー/操作方法", "サッカー/更新履歴", "ルール", "テニス/コマンド") },
    )

    @Test
    fun all() {
        val html = renderer.render("#ls", takeTitle = false).html
        kotlin.test.assertContains(html, """<ul class="pagelist">""")
        kotlin.test.assertContains(html, """<a href="/pages/%E3%82%B5%E3%83%83%E3%82%AB%E3%83%BC">サッカー</a>""")
        kotlin.test.assertContains(html, ">操作方法</a>")
        // ページの無い階層（テニス）は文字だけ、トップページは出さない
        kotlin.test.assertContains(html, "<li>テニス\n<ul>")
        kotlin.test.assertFalse(html.contains(">index<"))
    }

    @Test
    fun underPrefix() {
        val html = renderer.render("#ls(サッカー)", takeTitle = false).html
        kotlin.test.assertContains(html, ">操作方法</a>")
        kotlin.test.assertContains(html, ">更新履歴</a>")
        kotlin.test.assertFalse(html.contains("ルール"))
        kotlin.test.assertContains(renderer.render("#ls(無い)", takeTitle = false).html, "ページはまだありません")
    }
}
