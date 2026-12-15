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
        dir.resolve("block/magma.png").writeBytes(png)
        dir.resolve("items").createDirectories().resolve("magma_block.json")
            .writeText("""{"model":{"type":"minecraft:model","model":"minecraft:block/magma_block"}}""")
        dir.resolve("models/block").createDirectories().apply {
            resolve("magma_block.json").writeText("""{"parent":"minecraft:block/cube_all","textures":{"all":"minecraft:block/magma"}}""")
            resolve("cube_all.json").writeText("""{"parent":"block/cube","textures":{"particle":"#all"}}""")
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
        dir.resolve(".complete-v3").writeText("26.3")
        return root
    }

    @Test
    fun loadsPreparedTextures() {
        val t = McTextures(preparedTextures(), "26.3", NOPLogger.NOP_LOGGER)
        t.prepare()
        assertTrue(t.has("diamond") && t.has("stone") && t.has("grass_block"))
        assertEquals("grass_block_side.png", t.file("grass_block")!!.fileName.toString())
        assertEquals("magma.png", t.file("magma_block")!!.fileName.toString())

        val chest = javax.imageio.ImageIO.read(t.file("chest")!!.toFile())
        assertEquals(ChestIcon.SIZE, chest.width)
        assertEquals(0, chest.getRGB(0, 0) ushr 24) // 角は透明
        assertEquals(0xFF, chest.getRGB(ChestIcon.SIZE / 2, ChestIcon.SIZE / 2) ushr 24) // 真ん中はチェスト
        assertFalse(t.has("shield"))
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
