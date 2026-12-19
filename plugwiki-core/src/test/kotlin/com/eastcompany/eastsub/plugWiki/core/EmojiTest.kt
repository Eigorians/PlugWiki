package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EmojiTest {
    private val renderer = MarkdownRenderer(false, { false }, { it in setOf("diamond", "diamond_sword") })

    @Test
    fun replacesKnownNamesOnly() {
        val html = renderer.render(":diamond: と :DIAMOND_SWORD: と :nothing: と 12:30:00", takeTitle = false).html
        assertContains(html, """<img src="/mc/diamond.png" alt=":diamond:" title="diamond" class="mc-emoji" />""")
        assertContains(html, """<img src="/mc/diamond_sword.png" alt=":diamond_sword:" title="diamond_sword" class="mc-emoji" />""")
        assertContains(html, ":nothing:")
        assertContains(html, "12:30:00")
    }

    @Test
    fun tocKeepsHeadingEmoji() {
        val html = renderer.render("#contents\n\n## :diamond: **ダイヤ** の話\n\n## :nothing: なし\n", takeTitle = false).html
        val toc = html.substringAfter("<ul class=\"toc\">").substringBefore("</ul>")
        assertContains(toc, """<a href="#h1"><img src="/mc/diamond.png" alt=":diamond:" title="diamond" class="mc-emoji" /> ダイヤ の話</a>""")
        // 無い名前は文字のまま
        assertContains(toc, """<a href="#h2">:nothing: なし</a>""")
    }

    @Test
    fun notInCode() {
        val html = renderer.render("`:diamond:`\n\n```\n:diamond:\n```", takeTitle = false).html
        assertFalse(html.contains("<img"))
    }

    /** ネットにつながずに、保存済みの画像フォルダから読む */
    private fun preparedTextures(): Path {
        val root = Files.createTempDirectory("plugwiki-tex")
        val dir = root.resolve("26.3")
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        dir.resolve("item").createDirectories().resolve("diamond.png").writeBytes(png)
        dir.resolve("block").createDirectories().apply {
            resolve("stone.png").writeBytes(png)
            resolve("grass_block_top.png").writeBytes(png)
            resolve("grass_block_side.png").writeBytes(png)
        }
        // magma_block の画像は block/magma.png（ID とファイル名が違う）。items と models からたどれる
        val magma = java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB).apply {
            for (y in 0 until 16) for (x in 0 until 16) setRGB(x, y, 0xFFD06020.toInt())
        }
        javax.imageio.ImageIO.write(magma, "png", dir.resolve("block/magma.png").toFile())
        dir.resolve("items").createDirectories().resolve("magma_block.json")
            .writeText("""{"model":{"type":"minecraft:model","model":"minecraft:block/magma_block"}}""")
        dir.resolve("models/block").createDirectories().apply {
            resolve("magma_block.json").writeText("""{"parent":"minecraft:block/cube_all","textures":{"all":"minecraft:block/magma"}}""")
            resolve("cube_all.json").writeText(
                """{"parent":"block/cube","textures":{"particle":"#all","down":"#all","up":"#all","north":"#all","south":"#all","east":"#all","west":"#all"}}"""
            )
            // ブロックの形（立体の絵にする）
            resolve("cube.json").writeText(
                """{"parent":"block/block","elements":[{"from":[0,0,0],"to":[16,16,16],"faces":{
                   "down":{"texture":"#down"},"up":{"texture":"#up"},"north":{"texture":"#north"},
                   "south":{"texture":"#south"},"east":{"texture":"#east"},"west":{"texture":"#west"}}}]}"""
            )
        }
        // チェストは特別な描き方。ふだんの見た目（fallback）の画像から絵を作る（クリスマスの絵は使わない）
        val chestTex = java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB).apply {
            for (y in 0 until 64) for (x in 0 until 64) setRGB(x, y, 0xFF8B5A2B.toInt())
        }
        javax.imageio.ImageIO.write(chestTex, "png", dir.resolve("entity/chest").createDirectories().resolve("normal.png").toFile())
        dir.resolve("items/chest.json").writeText(
            """{"model":{"type":"minecraft:select","property":"minecraft:local_time","pattern":"MM-dd",""" +
                """"cases":[{"when":["12-25"],"model":{"type":"minecraft:special","base":"minecraft:item/chest","model":{"type":"minecraft:chest","texture":"minecraft:christmas"}}}],""" +
                """"fallback":{"type":"minecraft:special","base":"minecraft:item/chest","model":{"type":"minecraft:chest","texture":"minecraft:normal"}}}}""",
        )
        // 盾など、絵が作れない特別なもの
        dir.resolve("items/shield.json").writeText(
            """{"model":{"type":"minecraft:special","base":"minecraft:item/shield","model":{"type":"minecraft:shield"}}}""",
        )
        // 旗も特別な描き方。棒と横棒の画像（banner_base）に、色を付けた布の型（base）を重ねて絵を作る
        val bannerBase = java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB).apply {
            for (y in 0 until 64) for (x in 0 until 64) setRGB(x, y, 0xFF6B4A2B.toInt()) // 木の色
        }
        val bannerMask = java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB).apply {
            for (y in 0 until 42) for (x in 0 until 42) setRGB(x, y, 0xFFFFFFFF.toInt()) // 布のところだけ白い型
        }
        dir.resolve("entity/banner").createDirectories().apply {
            javax.imageio.ImageIO.write(bannerBase, "png", resolve("banner_base.png").toFile())
            javax.imageio.ImageIO.write(bannerMask, "png", resolve("base.png").toFile())
        }
        for (color in listOf("red", "white")) dir.resolve("items/${color}_banner.json").writeText(
            """{"model":{"type":"minecraft:special","base":"minecraft:item/template_banner","model":{"type":"minecraft:banner","color":"$color"}}}""",
        )
        dir.resolve(".complete-v4").writeText("26.3")
        return root
    }

    @Test
    fun loadsPreparedTextures() {
        val t = McTextures(preparedTextures(), "26.3", NOPLogger.NOP_LOGGER)
        t.prepare()
        assertTrue(t.has("diamond") && t.has("stone") && t.has("grass_block"))
        assertEquals("grass_block_side.png", t.file("grass_block")!!.fileName.toString())
        // ブロックは立体の絵（icons3d）。面ごとに明るさが違う
        val magma = t.file("magma_block")!!
        assertEquals("icons3d", magma.parent.fileName.toString())
        val img = javax.imageio.ImageIO.read(magma.toFile())
        val shades = (0 until img.width step 4).flatMap { x -> (0 until img.height step 4).map { y -> img.getRGB(x, y) } }
            .filter { it ushr 24 > 200 }.toSet()
        assertTrue(shades.size >= 2, "立体に見える: $shades")
        // 2 回目は保存した絵を使う（描き直さない）
        val time = Files.getLastModifiedTime(magma)
        McTextures(t.root, "26.3", NOPLogger.NOP_LOGGER).apply { prepare() }.let { again ->
            assertEquals(magma, again.file("magma_block"))
        }
        assertEquals(time, Files.getLastModifiedTime(magma))

        val chest = javax.imageio.ImageIO.read(t.file("chest")!!.toFile())
        assertEquals(ChestIcon.SIZE, chest.width)
        assertEquals(0, chest.getRGB(0, 0) ushr 24) // 角は透明
        assertEquals(0xFF, chest.getRGB(ChestIcon.SIZE / 2, ChestIcon.SIZE / 2) ushr 24) // 真ん中はチェスト
        assertFalse(t.has("shield"))

        // 旗: 真ん中は布の色（赤）。白い旗とは別の絵
        val red = javax.imageio.ImageIO.read(t.file("red_banner")!!.toFile())
        assertEquals(BannerIcon.SIZE, red.width)
        assertEquals(0, red.getRGB(0, BannerIcon.SIZE - 1) ushr 24) // 角は透明
        val c = red.getRGB(BannerIcon.SIZE / 2, BannerIcon.SIZE / 2)
        assertTrue((c shr 16 and 0xFF) > 2 * (c shr 8 and 0xFF), "布が赤い: ${Integer.toHexString(c)}")
        assertTrue(t.has("white_banner"))
        assertFalse(t.file("white_banner") == t.file("red_banner"))
    }

    @Test
    fun servesEmojiAndList() = testApplication {
        val pages = Files.createTempDirectory("plugwiki-emoji")
        val wiki = PlugWikiCore(
            WikiConfig(pagesDir = pages, apiKey = "k", minecraftVersion = "26.3", texturesDir = preparedTextures(), port = 0),
            NOPLogger.NOP_LOGGER,
        )
        wiki.start()
        try {
            repeat(50) { if (wiki.textures()?.isReady != true) Thread.sleep(20) }
            application { wikiModule(wiki) }
            assertEquals(HttpStatusCode.OK, client.get("/mc/diamond.png").status)
            assertEquals(HttpStatusCode.NotFound, client.get("/mc/nothing.png").status)
            assertEquals(HttpStatusCode.NotFound, client.get("/mc/..%2F..%2Fsecret.png").status)
            assertContains(client.get("/emoji").bodyAsText(), "data-name=\"grass_block\"")
            val api = client.get("/api/emoji").bodyAsText()
            assertContains(api, "\"ready\":true")
            assertContains(api, "\"magma_block\"")
            wiki.putPage("ショップ", "| :diamond: ダイヤ | 100 |\n|:--|--:|")
            assertContains(client.get("/pages/%E3%82%B7%E3%83%A7%E3%83%83%E3%83%97").bodyAsText(), "class=\"mc-emoji\"")
        } finally {
            wiki.stop()
        }
    }
}
