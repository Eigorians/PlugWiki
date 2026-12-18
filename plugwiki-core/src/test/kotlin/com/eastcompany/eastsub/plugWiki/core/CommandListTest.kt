package com.eastcompany.eastsub.plugWiki.core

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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommandListTest {
    private fun wiki() = PlugWikiCore(
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-cmd"), apiKey = "k", mcEmoji = false, resourcePackDirs = emptyList()),
        NOPLogger.NOP_LOGGER,
    )

    @Test
    fun description() {
        assertEquals("ショップを開く。売り買いができる。", CommandList.description("# /shop\n\nショップを開く。\n売り買いができる。\n\n## 使い方\n詳しく"))
        // 目次・見出し・表・コードは飛ばす
        assertEquals("説明", CommandList.description("# /a\n#contents\n```\ncode\n```\n| a |\n|--|\n説明\n"))
        assertEquals("", CommandList.description("# /a\n\n## 使い方"))
        assertTrue(CommandList.description("# /a\n" + "あ".repeat(300)).endsWith("…"))
    }

    @Test
    fun listIsBuiltFromCommandPages() = testApplication {
        val wiki = wiki()
        wiki.putPage("Shop", "# ショッププラグイン")
        wiki.publishPage("commands/Shop/shop", "# /shop <sell|buy>\n\nショップを開く。`/shop sell` で売る\n\n## 使い方\n…")
        wiki.publishPage("commands/Shop/shop/sell", "# /shop sell\n\n分けたページ")
        wiki.putPage("commands/Arena/arena", "# /arena\n\nアリーナに入る")

        val md = assertNotNull(wiki.getPage("commands"))
        assertContains(md, "## [[Shop>Shop]]")
        assertContains(md, "## Arena")
        assertContains(md, "| [`/shop <sell\\|buy>`](/pages/commands/Shop/shop) | ショップを開く。`/shop sell` で売る |")
        assertContains(md, "| [`/arena`](/pages/commands/Arena/arena) | アリーナに入る |")
        assertFalse(md.contains("分けたページ"), "下に分けたページは一覧に出さない")
        assertTrue(md.indexOf("## Arena") < md.indexOf("## [[Shop"), "プラグインは名前順")
        assertEquals(Source.LIVE, wiki.meta("commands")?.kind, "自動のページなので編集できない")

        application { wikiModule(wiki) }
        val html = client.get("/commands").bodyAsText()
        assertContains(html, "コマンド一覧")
        assertContains(html, """<a href="/pages/commands/Shop/shop"><code>/shop &lt;sell|buy&gt;</code></a>""")

        // 消したら一覧からも消える。中身が変われば一覧も変わる
        wiki.deletePage("commands/Arena/arena")
        wiki.putPage("commands/Shop/shop", "# /shop\n\n新しい説明")
        val after = wiki.getPage("commands")!!
        assertFalse(after.contains("arena"))
        assertContains(after, "| [`/shop`](/pages/commands/Shop/shop) | 新しい説明 |")
    }

    @Test
    fun emptyListOnStart() {
        val wiki = wiki()
        assertNull(wiki.getPage("commands"))
        wiki.publishCommandList()
        assertContains(wiki.getPage("commands")!!, "まだコマンドのページがありません")
    }

    @Test
    fun recipePage() {
        val sword = RecipeList.Item("casino.sword", 1, "伝説の|剣")
        val md = RecipeList.page(
            listOf(
                RecipeList.Recipe(
                    "myplugin", "legend_sword",
                    listOf(listOf(null, RecipeList.Item("diamond"), null), listOf(null, RecipeList.Item("diamond"), null), listOf(null, RecipeList.Item("stick", label = "stick など"), null)),
                    sword,
                ),
                RecipeList.Recipe("myplugin", "chips", listOf(listOf(RecipeList.Item("gold_nugget"), RecipeList.Item("red_dye"))), RecipeList.Item("casino.chips.red", 8), shapeless = true),
            ),
        )
        assertContains(md, "## myplugin（2）")
        assertContains(md, "```inventory 作業台 「伝説の 剣」\n | diamond | \n | diamond | \n | stick「stick など」 | \n-> casino.sword「伝説の 剣」\n```")
        assertContains(md, "```inventory 作業台 「casino.chips.red（形は自由）」\ngold_nugget | red_dye | \n")
        assertContains(md, "-> casino.chips.red*8")

        // GUI として読める
        val gui = InventoryGui.parse("inventory 作業台", " | diamond | \n | diamond | \n | stick「stick など」 | \n-> casino.sword「伝説の 剣」")
        assertEquals("casino.sword", gui.result?.item)
        assertEquals("stick など", gui.rows[2][1]?.label)

        assertContains(RecipeList.page(emptyList()), "プラグインが足したレシピはありません")
    }
}
