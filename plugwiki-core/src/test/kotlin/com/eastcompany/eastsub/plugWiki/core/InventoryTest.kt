package com.eastcompany.eastsub.plugWiki.core

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InventoryTest {
    private val known = setOf("diamond_sword", "emerald", "diamond", "stick", "black_stained_glass_pane", "casino.chips.red")
    private val renderer = MarkdownRenderer(false, pageExists = { false }, emojiExists = { it in known })

    private fun html(md: String) = renderer.render(md, takeTitle = false).html

    /** custom_model_data の文字まで付けた名前は、パックに無ければアイテムのふだんの絵になる */
    @Test
    fun customModelDataNameFallsBack() {
        val html = html("```inventory チェスト 1段\nminecraft.diamond.app_chat | casino.chips.red.big | minecraft.nothing.x\n```")
        assertTrue(html.contains("/mc/diamond.png"), html)
        assertTrue(html.contains("/mc/casino.chips.red.png"), html)
        assertFalse(html.contains("/mc/minecraft.nothing"), html)
    }

    @Test
    fun parsesChest() {
        val gui = InventoryGui.parse(
            "inventory チェスト 3段 「ショップ」",
            "black_stained_glass_pane | :diamond_sword:#1「伝説の剣」 | | emerald*12#2\n\n| casino.chips.red*64",
        )
        assertEquals(InventoryGui.Kind.CHEST, gui.kind)
        assertEquals("ショップ", gui.title)
        assertEquals(3, gui.rows.size)
        assertTrue(gui.rows.all { it.size == 9 })
        assertEquals(InventoryGui.Slot("diamond_sword", null, "1", "伝説の剣"), gui.rows[0][1])
        assertNull(gui.rows[0][2])
        assertEquals(InventoryGui.Slot("emerald", "12", "2", null), gui.rows[0][3])
        assertTrue(gui.rows[1].all { it == null }, "空の行は空の段")
        assertEquals("casino.chips.red", gui.rows[2][1]?.item)
        assertEquals("64", gui.rows[2][1]?.count)

        // 段の数を書かなければ行の数、ラージチェストは 6 段。多すぎる段は 6 まで
        assertEquals(2, InventoryGui.parse("inventory", "a\nb").rows.size)
        assertEquals(6, InventoryGui.parse("inventory ラージチェスト", "a").rows.size)
        assertEquals(6, InventoryGui.parse("inventory 9段", "a").rows.size)
        assertEquals("チェスト", InventoryGui.parse("inventory", "a").title)
    }

    @Test
    fun parsesCrafting() {
        val gui = InventoryGui.parse("inventory 作業台", " | diamond#1 | \n | diamond#1 | \n | stick#2 | \n-> diamond_sword#3")
        assertEquals(InventoryGui.Kind.CRAFTING, gui.kind)
        assertEquals("作業台", gui.title)
        assertEquals(3, gui.rows.size)
        assertEquals("diamond", gui.rows[0][1]?.item)
        assertEquals("stick", gui.rows[2][1]?.item)
        assertEquals(InventoryGui.Slot("diamond_sword", null, "3", null), gui.result)
    }

    @Test
    fun rendersSlotsAndLinksDescriptions() {
        val out = html(
            """
            ```inventory チェスト 1段 「ショップ」
            black_stained_glass_pane | diamond_sword#1「伝説の<剣>」 | emerald*12#2 | unknown_item#2
            ```

            1. 剣の **説明**
            2. エメラルドの説明

            あとの文章
            """.trimIndent(),
        )
        assertContains(out, """<div class="inv" id="inv1"><div class="inv-title">ショップ</div>""")
        assertContains(out, """<div class="inv-slot" data-n="1" data-name="伝説の&lt;剣&gt;"><img src="/mc/diamond_sword.png"""")
        assertContains(out, """<span class="inv-count">12</span>""")
        assertContains(out, """<a class="inv-badge" href="#inv1-1">1</a>""")
        // 絵文字の無いアイテムは名前の頭だけ
        assertContains(out, """<span class="inv-missing">unk</span>""")
        // すぐ下の番号付きリストが説明になる（番号のリンク先）
        assertContains(out, """<ol class="inv-desc">""")
        assertContains(out, """<li id="inv1-1" data-n="1" data-inv="inv1">剣の <strong>説明</strong></li>""")
        assertContains(out, """<li id="inv1-2" data-n="2" data-inv="inv1">""")
        assertContains(out, "<p>あとの文章</p>")
        assertFalse(out.contains("<code"), "コードとしては出さない")
        assertFalse(out.contains("<剣>"))
    }

    @Test
    fun craftingAndSeveralOnOnePage() {
        val out = html(
            """
            ```inventory 作業台
             | diamond#1 |
             | diamond#1 |
             | stick#2 |
            -> diamond_sword#3
            ```

            ```inventory
            emerald
            ```

            5. 番号は 5 から
            """.trimIndent(),
        )
        assertContains(out, """<div class="inv" id="inv1"><div class="inv-title">作業台</div><div class="inv-craft">""")
        assertContains(out, """<div class="inv-arrow">""")
        assertContains(out, """<div class="inv-slot big" data-n="3" data-name="diamond_sword">""")
        assertContains(out, """<div class="inv" id="inv2">""")
        assertContains(out, """<li id="inv2-5" data-n="5" data-inv="inv2">""")
    }

    /** 枠を「番号 + 線のある側」の文字にする。番号を出すマスは * を付ける */
    private fun frames(body: String) = InventoryGui.frames(InventoryGui.parse("inventory", body).rows).map { row ->
        row.map { f ->
            f?.let { it.number + (if (it.top) "t" else "") + (if (it.right) "r" else "") + (if (it.bottom) "b" else "") + (if (it.left) "l" else "") + (if (it.badge) "*" else "") }
        }
    }

    @Test
    fun sameNumbersShareOneFrame() {
        // 間の空きマスも入る。外の空きマスは入らない
        assertEquals(listOf("7tbl*", "7tb", "7tb", "7tb", "7trb", null, null, "1trbl*", null), frames("stick#7 | | stick#7 | | stick#7 | | | stick#1")[0])
        // 番号の無いアイテムや、ほかの番号をまたいではつながらない
        assertEquals(listOf("1trbl*", null, "1trbl*", "2trbl*", "1trbl*"), frames("stick#1 | stick | stick#1 | stick#2 | stick#1")[0].take(5))
        assertEquals(listOf("1trbl*", null, null, null, "1trbl*"), frames("stick#1 | | stick | | stick#1")[0].take(5))
        // 1 段おきの棚は、間の段も入って 1 つの枠になる
        val shelf = frames("stick#1 | | stick#1\n\nstick#1 | | stick#1")
        assertEquals(listOf("1tl*", "1t", "1tr"), shelf[0].take(3))
        assertEquals(listOf("1l", "1", "1r"), shelf[1].take(3))
        assertEquals(listOf("1bl", "1b", "1rb"), shelf[2].take(3))
        // 四角くない並びも、番号は 1 つ
        assertEquals(1, frames(" | stick#1\nstick#1 | stick#1").flatten().count { it?.endsWith("*") == true })
    }

    @Test
    fun emptySlotInFrameIsMarked() {
        val out = html("```inventory\ndiamond#3 | | diamond#3\n```\n\n3. ならび")
        assertContains(out, """<div class="inv-slot" data-n="3"><i class="inv-frame t b"></i></div>""")
        assertEquals(1, Regex("inv-badge").findAll(out).count(), "番号は枠に 1 つ")
    }

    @Test
    fun otherCodeBlocksStay() {
        val out = html("```kotlin\nval x = 1\n```\n\n#region(中)\n```inventory\nemerald\n```\n#endregion")
        assertContains(out, "<code class=\"language-kotlin\">")
        assertContains(out, """<div class="inv" id="inv1">""", message = "折りたたみの中でも使える")
    }

    @Test
    fun hopperAndDispenser() {
        val hopper = InventoryGui.parse("inventory ホッパー", "emerald | | diamond#1 | | stick | extra")
        assertEquals(InventoryGui.Kind.HOPPER, hopper.kind)
        assertEquals(listOf(5), hopper.rows.map { it.size })
        assertEquals("diamond", hopper.rows[0][2]?.item)

        val dispenser = InventoryGui.parse("inventory ディスペンサー", "emerald | emerald")
        assertEquals(InventoryGui.Kind.DISPENSER, dispenser.kind)
        assertEquals(listOf(3, 3, 3), dispenser.rows.map { it.size })
        assertEquals("ドロッパー", InventoryGui.parse("inventory dropper", "").title)

        val out = html("```inventory ホッパー 「仕分け」\nemerald | | diamond\n```")
        assertContains(out, """<div class="inv-title">仕分け</div><div class="inv-grid " style="--cols:5">""")
    }

    @Test
    fun brewingStand() {
        val labeled = InventoryGui.parse("inventory 醸造台", "燃料: blaze_powder\n材料: nether_wart#1\n瓶: potion#2 | potion#2 | potion#2")
        assertEquals(InventoryGui.Kind.BREWING, labeled.kind)
        assertEquals("blaze_powder", labeled.rows[0][0]?.item)
        assertEquals("nether_wart", labeled.rows[0][1]?.item)
        assertEquals(listOf("potion", "potion", "potion"), labeled.rows[1].map { it?.item })

        // ラベルを省くなら 1 行目が 燃料 | 材料、2 行目が瓶
        val plain = InventoryGui.parse("inventory brewing_stand", "blaze_powder | nether_wart\npotion | | potion")
        assertEquals("nether_wart", plain.rows[0][1]?.item)
        assertNull(plain.rows[1][1])

        val out = html("```inventory 醸造台\n材料: diamond#1\n瓶: emerald | emerald | emerald\n```")
        assertContains(out, """<div class="inv-brew">""")
        assertContains(out, """<div class="inv-slot b-ing" data-n="1" data-name="diamond">""")
        assertContains(out, """<div class="inv-slot b-bottle b-bottle3" data-name="emerald">""")
    }

    @Test
    fun anvilWithText() {
        val gui = InventoryGui.parse("inventory 金床", "名前: 「伝説の剣」\ndiamond_sword#1 | enchanted_book#2\n-> diamond_sword#3\nコスト: 5")
        assertEquals(InventoryGui.Kind.ANVIL, gui.kind)
        assertEquals("伝説の剣", gui.text)
        assertEquals("5", gui.cost)
        assertEquals("enchanted_book", gui.rows[0][1]?.item)
        assertEquals("diamond_sword", gui.result?.item)

        val out = html("```inventory 金床\nname: <b>剣</b>\ndiamond_sword | \n-> diamond_sword#1\n```")
        assertContains(out, """<div class="inv-name"><span class="inv-text">&lt;b&gt;剣&lt;/b&gt;</span></div>""")
        assertContains(out, """<div class="inv-plus">+</div>""")
        assertFalse(out.contains("inv-cost"), "コストを書かなければ出さない")
    }

    @Test
    fun anvilNameNumber() {
        val gui = InventoryGui.parse("inventory 金床", "名前: 「#1 の剣」#4\ndiamond_sword |")
        assertEquals("#1 の剣", gui.text, "名前の中の # はそのまま")
        assertEquals("4", gui.textNumber)
        assertNull(InventoryGui.parse("inventory 金床", "名前: 剣").textNumber)

        val out = html("```inventory 金床\n名前: 剣 #4\n```\n\n4. 名前の欄")
        assertContains(out, """<div class="inv-name" data-n="4"><span class="inv-text">剣</span><a class="inv-badge" href="#inv1-4">4</a></div>""")
        assertContains(out, """<li id="inv1-4" data-n="4" data-inv="inv1">""")
    }

    @Test
    fun slotOpensAnotherScreen() {
        val gui = InventoryGui.parse("inventory", "diamond#1「購入」 -> 購入画面 | emerald → 「ルール」 | stick")
        assertEquals("購入画面", gui.rows[0][0]?.goto)
        assertEquals("購入", gui.rows[0][0]?.label)
        assertEquals("1", gui.rows[0][0]?.number)
        assertEquals("ルール", gui.rows[0][1]?.goto)
        assertNull(gui.rows[0][2]?.goto)

        val out = html(
            """
            ```inventory チェスト 1段 「メニュー」
            diamond#1「購入」 -> 購入画面 | emerald -> ルール
            ```

            ```inventory ホッパー 「購入画面」
            diamond | | stick -> メニュー
            ```
            """.trimIndent(),
        )
        // 同じページの GUI へ
        assertContains(out, """<div class="inv-slot go" data-n="1" data-name="購入" data-go="#inv2" data-go-name="購入画面">""")
        assertContains(out, """<a class="inv-go" href="#inv2" title="購入画面">""")
        assertContains(out, """data-go="#inv1" data-go-name="メニュー"""")
        // 無ければ同じ名前のページへ
        assertContains(out, """data-go="/pages/%E3%83%AB%E3%83%BC%E3%83%AB"""")
    }

    @Test
    fun gotoHeadingOnSamePage() {
        val out = html(
            """
            ```inventory チェスト 1段 「アプリ」
            diamond「ダイヤ」 -> #ダイヤの話 | emerald -> #無い見出し
            ```

            ## :diamond: ダイヤの話

            本文
            """.trimIndent(),
        )
        // 見出しの絵文字を除いた文字で探す
        assertContains(out, """data-go="#h1" data-go-name="#ダイヤの話"""")
        assertContains(out, """<h2 id="h1">""")
        // 無い見出しは飛ばない（矢印も出さない）
        assertFalse(out.contains("無い見出し\""))
    }
}
