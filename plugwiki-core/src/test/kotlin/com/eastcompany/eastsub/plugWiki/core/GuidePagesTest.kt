package com.eastcompany.eastsub.plugWiki.core

import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** 記法ガイドと開発者向けのページは、起動のたびにこの版の内容にする（人が直していれば上書きしない） */
class GuidePagesTest {
    private val syntax = DefaultPages.guides().first { it.first == "記法ガイド" }.second

    private fun wiki(dir: Path) = PlugWikiCore(
        WikiConfig(pagesDir = dir.resolve("pages"), apiKey = "k", mcEmoji = false, port = 0),
        NOPLogger.NOP_LOGGER,
    )

    private fun <T> running(w: PlugWikiCore, block: () -> T): T {
        w.start()
        try {
            return block()
        } finally {
            w.stop()
        }
    }

    @Test
    fun oldGuideIsUpdated() {
        val dir = Files.createTempDirectory("plugwiki-guides")
        // 前の版が最初の起動で作ったまま（記録なし）のページ
        PageStore(dir.resolve("pages")).apply {
            write("index", "# トップ")
            write("記法ガイド", "# 記法ガイド\n古い説明")
        }
        val w = wiki(dir)
        running(w) {
            assertEquals(syntax, w.getPage("記法ガイド"))
            assertContains(w.getPage("記法ガイド")!!, "#app(")
            assertNotNull(w.getPage("開発者向け/プラグインから使う"))
            assertEquals("# トップ", w.getPage("index"), "トップページは書き換えない")
        }
        // 2 回目の起動では何も変わらない（記録も増えない）
        val count = w.meta("記法ガイド")!!.history.size
        running(wiki(dir)) {}
        assertEquals(count, wiki(dir).meta("記法ガイド")!!.history.size)
    }

    @Test
    fun humanEditIsKept() {
        val dir = Files.createTempDirectory("plugwiki-guides")
        // 前の版で、人が Web で記法ガイドを直していた（記録に人の編集がある）
        PageStore(dir.resolve("pages")).write("index", "# トップ")
        val first = wiki(dir)
        first.write("記法ガイド", "# 記法ガイド\nうちの決まり", Source.HUMAN, "Steve")
        running(wiki(dir)) {}
        val w = wiki(dir)
        assertEquals("# 記法ガイド\nうちの決まり", w.getPage("記法ガイド"))
        assertEquals("Steve", w.meta("記法ガイド")!!.humanEdit?.by)

        // 最新にしたあとで人が直しても、次の起動で上書きしない
        val dir2 = Files.createTempDirectory("plugwiki-guides")
        val w2 = wiki(dir2)
        running(w2) {}
        w2.write("記法ガイド", "# 記法ガイド\n直した", Source.HUMAN, "Alex")
        running(wiki(dir2)) {}
        assertEquals("# 記法ガイド\n直した", wiki(dir2).getPage("記法ガイド"))
    }
}
