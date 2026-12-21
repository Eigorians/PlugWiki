package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResourcePackTest {
    private fun png(argb: Int, size: Int = 16): ByteArray {
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until size) for (y in 0 until size) img.setRGB(x, y, argb)
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    /** 展開したパック: 平らなアイテム（ruby）と、立体のアイテム（cube）、描けないアイテム（broken） */
    private fun dirPack(root: Path): Path {
        val a = root.resolve("assets/test")
        a.resolve("items").createDirectories()
        a.resolve("models/item").createDirectories()
        a.resolve("models/block").createDirectories()
        a.resolve("textures/item").createDirectories()
        a.resolve("textures/block").createDirectories()
        a.resolve("items/ruby.json").writeText("""{"model":{"type":"minecraft:model","model":"test:item/ruby"}}""")
        a.resolve("models/item/ruby.json").writeText("""{"parent":"minecraft:item/generated","textures":{"layer0":"test:item/ruby"}}""")
        a.resolve("textures/item/ruby.png").writeBytes(png(0xFFE01030.toInt()))
        a.resolve("items/cube.json").writeText(
            """{"model":{"type":"minecraft:select","property":"minecraft:display_context","cases":[{"when":"gui","model":{"type":"minecraft:model","model":"test:block/cube"}}],"fallback":{"type":"minecraft:model","model":"test:item/ruby"}}}"""
        )
        a.resolve("models/block/cube.json").writeText(
            """{"parent":"minecraft:block/block","textures":{"all":"test:block/stone"},
               "elements":[{"from":[0,0,0],"to":[16,16,16],"faces":{
                 "north":{"texture":"#all"},"south":{"texture":"#all"},"east":{"texture":"#all"},
                 "west":{"texture":"#all"},"up":{"texture":"#all"},"down":{"texture":"#all"}}}]}"""
        )
        a.resolve("textures/block/stone.png").writeBytes(png(0xFF808080.toInt()))
        // 先頭に BOM があるファイルと、{"sprite": ...} の形のテクスチャ
        a.resolve("items/bom.json").writeText("\uFEFF" + """{"model":{"type":"minecraft:model","model":"test:item/bom"}}""")
        a.resolve("models/item/bom.json").writeText("\uFEFF" + """{"parent":"item/generated","textures":{"layer0":{"sprite":"test:item/ruby","force_translucent":true}}}""")
        // 重ねるもの（インベントリでは composite）: ruby の上に、別のパックの blue の右半分
        a.resolve("items/combo.json").writeText(
            """{"model":{"type":"minecraft:select","property":"minecraft:display_context","cases":[{"when":["gui"],"model":{"type":"minecraft:composite","models":[
               {"type":"minecraft:model","model":"test:item/ruby"},{"type":"minecraft:model","model":"other:item/half"}]}}],
               "fallback":{"type":"minecraft:model","model":"test:item/ruby"}}}"""
        )
        a.resolve("items/broken.json").writeText("""{"model":{"type":"minecraft:model","model":"test:item/nothing"}}""")
        // minecraft の名前空間は絵文字にしない
        root.resolve("assets/minecraft/items").createDirectories()
        root.resolve("assets/minecraft/items/diamond.json").writeText("""{"model":{"type":"minecraft:model","model":"test:item/ruby"}}""")
        return root
    }

    /** zip のパック（other:gem/blue） */
    private fun zipPack(file: Path): Path {
        ZipOutputStream(Files.newOutputStream(file)).use { z ->
            fun put(name: String, bytes: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() }
            put("pack.mcmeta", """{"pack":{"pack_format":64,"description":""}}""".toByteArray())
            put("assets/other/items/gem/blue.json", """{"model":{"type":"minecraft:model","model":"other:item/blue"}}""".toByteArray())
            put("assets/other/models/item/blue.json", """{"parent":"item/generated","textures":{"layer0":"other:item/blue"}}""".toByteArray())
            put("assets/other/textures/item/blue.png", png(0xFF2040E0.toInt()))
            put("assets/other/models/item/half.json", """{"parent":"item/generated","textures":{"layer0":"other:item/half"}}""".toByteArray())
            val half = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).apply { for (x in 8 until 16) for (y in 0 until 16) setRGB(x, y, 0xFF2040E0.toInt()) }
            put("assets/other/textures/item/half.png", ByteArrayOutputStream().also { ImageIO.write(half, "png", it) }.toByteArray())
            // 同じ名前は先のパックが優先
            put("assets/test/items/ruby.json", """{"model":{"type":"minecraft:model","model":"other:item/blue"}}""".toByteArray())
        }
        return file
    }

    /** フォルダの中身（ファイル・大きさ・更新日時）。リソースパックに手を付けていないかを見る */
    private fun snapshot(root: Path): Map<String, String> = Files.walk(root).use { s ->
        s.toList().associate { p ->
            root.relativize(p).invariantSeparatorsPathString to
                (if (p.isRegularFile()) "${Files.size(p)}:${p.getLastModifiedTime().toMillis()}" else "dir")
        }
    }

    /** フォルダを zip にする */
    private fun zipDir(src: Path, file: Path): Path {
        ZipOutputStream(Files.newOutputStream(file)).use { z ->
            Files.walk(src).use { s ->
                s.filter { it.isRegularFile() }.sorted().forEach { f ->
                    z.putNextEntry(ZipEntry(src.relativize(f).invariantSeparatorsPathString)); z.write(Files.readAllBytes(f)); z.closeEntry()
                }
            }
        }
        return file
    }

    private class Setup(val base: Path, val main: Path, val extra: Path, val src: Path) {
        operator fun component1() = base
        operator fun component2() = main
        operator fun component3() = extra
    }

    /** main フォルダに main.zip（と、読まない展開済みのフォルダ）、extra フォルダに event.zip */
    private fun setup(): Setup {
        val base = Files.createTempDirectory("plugwiki-packs")
        val src = dirPack(base.resolve("src"))
        val main = base.resolve("server-packs").createDirectories()
        zipDir(src, main.resolve("main.zip"))
        // 展開したパックのフォルダは読まない（zip だけ）
        main.resolve("extracted/assets/loose/items").createDirectories()
        main.resolve("extracted/assets/loose/items/thing.json").writeText("""{"model":{"type":"minecraft:model","model":"test:item/ruby"}}""")
        val extra = base.resolve("extra").createDirectories()
        zipPack(extra.resolve("event.zip"))
        return Setup(base, main, extra, src)
    }

    /** フォルダの中の zip（名前順。展開したフォルダは入れない） */
    private fun zips(vararg dirs: Path): () -> List<Path> = {
        dirs.flatMap { d ->
            if (!d.isDirectory()) emptyList()
            else Files.list(d).use { s -> s.filter { it.isRegularFile() && it.toString().endsWith(".zip") }.sorted().toList() }
        }
    }

    private fun color(p: Path): Int {
        val img = ImageIO.read(p.toFile())
        return img.getRGB(img.width / 2, img.height / 2)
    }

    /** custom_model_data の文字で見た目を分けたアイテムは、分けた先ごとにも絵文字になる（スマホのアプリのアイコンなど） */
    @Test
    fun customModelDataCasesBecomeEmoji() {
        val dir = Files.createTempDirectory("plugwiki-cmd")
        val zip = dir.resolve("phone.zip")
        fun model(m: String) = """{"type":"minecraft:model","model":"$m"}"""
        fun app(name: String) = """{"type":"minecraft:select","property":"minecraft:custom_model_data","index":1,
            "cases":[{"when":"badge_1","model":{"type":"minecraft:composite","models":[${model("smartphone:item/app/$name")},${model("smartphone:item/badge_1")}]}}],
            "fallback":${model("smartphone:item/app/$name")}}"""
        ZipOutputStream(Files.newOutputStream(zip)).use { z ->
            fun put(name: String, bytes: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() }
            // ゲームの名札を上書きして、文字ごとにアプリのアイコンにする
            put("assets/minecraft/items/name_tag.json", """{"model":{"type":"minecraft:select","property":"minecraft:custom_model_data","index":0,
                "cases":[{"when":"app_chat","model":${app("chat")}},{"when":["app_phone","app_call"],"model":${app("phone")}},{"when":"App_Bad","model":${app("chat")}}],
                "fallback":${model("minecraft:item/name_tag")}}}""".toByteArray())
            // 独自のアイテムなら、ふだんの見た目も絵文字になる
            put("assets/smartphone/items/phone.json", """{"model":{"type":"minecraft:select","property":"minecraft:custom_model_data",
                "cases":[{"when":"red","model":${model("smartphone:item/app/chat")}}],"fallback":${model("smartphone:item/app/phone")}}}""".toByteArray())
            // 本物のアイテムと名前がぶつかったら、本物が優先
            put("assets/smartphone/items/phone/red.json", """{"model":${model("smartphone:item/app/phone")}}""".toByteArray())
            for ((n, c) in listOf("chat" to 0xFFE01030.toInt(), "phone" to 0xFF2040E0.toInt())) {
                put("assets/smartphone/models/item/app/$n.json", """{"parent":"item/generated","textures":{"layer0":"smartphone:item/app/$n"}}""".toByteArray())
                put("assets/smartphone/textures/item/app/$n.png", png(c))
            }
            put("assets/smartphone/models/item/badge_1.json", """{"parent":"item/generated","textures":{"layer0":"smartphone:item/badge_1"}}""".toByteArray())
            val badge = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).apply { setRGB(15, 0, 0xFFFFFF00.toInt()) }
            put("assets/smartphone/textures/item/badge_1.png", ByteArrayOutputStream().also { ImageIO.write(badge, "png", it) }.toByteArray())
        }
        val packs = ResourcePackEmoji({ listOf(zip) }, dir.resolve("cache"), NOPLogger.NOP_LOGGER)
        packs.scan()
        assertEquals(
            listOf("minecraft.name_tag.app_call", "minecraft.name_tag.app_chat", "minecraft.name_tag.app_phone", "smartphone.phone", "smartphone.phone.red"),
            packs.names(),
        )
        assertFalse(packs.has("minecraft.name_tag"), "ゲームのアイテムのふだんの見た目は、ゲームの絵文字のまま")
        // 分けた先の見た目（2 段目のバッジは付けない、ふだんの見た目）
        assertEquals(0xFFE01030.toInt(), color(assertNotNull(packs.file("minecraft.name_tag.app_chat"))))
        assertEquals(0xFF2040E0.toInt(), color(assertNotNull(packs.file("minecraft.name_tag.app_call"))))
        assertEquals(0xFF2040E0.toInt(), color(assertNotNull(packs.file("smartphone.phone"))))
        // phone/red という本物のアイテムがあるので、そちらの見た目（青）
        assertEquals(0xFF2040E0.toInt(), color(assertNotNull(packs.file("smartphone.phone.red"))))
    }

    @Test
    fun indexesOnlyZips() {
        val (base, main, extra) = setup()
        val packs = ResourcePackEmoji(zips(main, extra, base.resolve("addon")), base.resolve("cache"), NOPLogger.NOP_LOGGER)
        packs.scan()
        assertEquals(listOf("other.gem.blue", "test.bom", "test.broken", "test.combo", "test.cube", "test.ruby"), packs.names())
        assertEquals(2, packs.packCount)
        assertFalse(packs.has("minecraft.diamond"))
        assertFalse(packs.has("loose.thing"), "展開したフォルダは読まない")
    }

    @Test
    fun rendersOnceAndLeavesPacksUntouched() {
        val (base, main, extra) = setup()
        val before = snapshot(base.resolve("server-packs")) + snapshot(extra)
        val cache = base.resolve("cache")
        val packs = ResourcePackEmoji(zips(main, extra), cache, NOPLogger.NOP_LOGGER)
        packs.scan()

        val ruby = assertNotNull(packs.file("test.ruby"))
        assertTrue(ruby.startsWith(cache.toAbsolutePath()))
        assertEquals(0xFFE01030.toInt(), color(ruby), "先のパックの ruby を使う")
        assertEquals(0xFF2040E0.toInt(), color(assertNotNull(packs.file("other.gem.blue"))))

        // 立体: 面ごとに明るさが違う、透けていない絵
        val cube = ImageIO.read(assertNotNull(packs.file("test.cube")).toFile())
        val colors = (0 until cube.width step 4).flatMap { x -> (0 until cube.height step 4).map { y -> cube.getRGB(x, y) } }
            .filter { it ushr 24 > 200 }.toSet()
        assertTrue(colors.size >= 2, "立体に見える（面の明るさが違う）: $colors")
        assertEquals(0, cube.getRGB(0, 0) ushr 24, "角は透明")

        assertEquals(0xFFE01030.toInt(), color(assertNotNull(packs.file("test.bom"))), "BOM 付きの JSON と sprite の形も読める")
        val combo = ImageIO.read(assertNotNull(packs.file("test.combo")).toFile())
        assertEquals(0xFFE01030.toInt(), combo.getRGB(2, 8), "composite: 下のモデル")
        assertEquals(0xFF2040E0.toInt(), combo.getRGB(combo.width - 2, 8), "composite: 上に重ねたモデル")

        // 描けないものは null で、次からはやり直さない。絵文字にもしない
        assertTrue(packs.has("test.broken"))
        assertNull(packs.file("test.broken"))
        assertNull(packs.file("test.broken"))
        assertFalse(packs.has("test.broken"))
        assertEquals(listOf("test.broken"), packs.failedNames())

        // 2 回目は保存した絵を使う（描き直さない）。再起動しても同じ
        val firstTime = ruby.getLastModifiedTime()
        Thread.sleep(20)
        assertEquals(ruby, packs.file("test.ruby"))
        val again = ResourcePackEmoji(zips(main, extra), cache, NOPLogger.NOP_LOGGER).apply { scan() }
        assertEquals(ruby, again.file("test.ruby"))
        assertEquals(firstTime, ruby.getLastModifiedTime())

        // 元のリソースパックは何も変わっていない
        assertEquals(before, snapshot(base.resolve("server-packs")) + snapshot(extra))
    }

    @Test
    fun rerendersWhenPackChanges() {
        val setup = setup()
        val (base, main, extra) = setup
        val cache = base.resolve("cache")
        val packs = ResourcePackEmoji(zips(main, extra), cache, NOPLogger.NOP_LOGGER).apply { scan() }
        val old = assertNotNull(packs.file("test.ruby"))

        // zip を差し替える
        setup.src.resolve("assets/test/textures/item/ruby.png").writeBytes(png(0xFF10E030.toInt()))
        val zip = zipDir(setup.src, main.resolve("main.zip"))
        Files.setLastModifiedTime(zip, FileTime.fromMillis(System.currentTimeMillis() + 5_000))
        packs.scan()

        val new = assertNotNull(packs.file("test.ruby"))
        assertNotEquals(old.parent, new.parent)
        assertEquals(0xFF10E030.toInt(), color(new))
        assertFalse(old.parent.exists(), "古い絵は消す")
    }

    @Test
    fun wikiShowsPackEmoji() = testApplication {
        val (base, main, extra) = setup()
        val wiki = PlugWikiCore(
            WikiConfig(pagesDir = base.resolve("wiki/pages"), apiKey = "k", mcEmoji = false, port = 0),
            NOPLogger.NOP_LOGGER,
        )
        wiki.start()
        try {
            // 配る zip が無いうちは、リソースパックの絵文字は無い
            repeat(100) { if (wiki.packEmoji()?.isReady != true) Thread.sleep(20) }
            assertTrue(wiki.packEmoji()!!.names().isEmpty())
            // プラグインが zip を配ると、それを読んで絵文字にする（先に並ぶ zip が優先）
            wiki.putDownload("A/main.zip", main.resolve("main.zip"))
            wiki.putDownload("B/event.zip", extra.resolve("event.zip"))
            repeat(250) { if (wiki.getPage(PagePaths.PACK_EMOJI)?.contains("## other") != true) Thread.sleep(20) }
            application { wikiModule(wiki) }

            // 読み込みが済むと、全部を並べたページが自動でできる（描けなかったものは別に並べる）
            val sample = assertNotNull(wiki.getPage(PagePaths.PACK_EMOJI))
            assertContains(sample, ":test.cube: `test.cube`")
            assertContains(sample, "## other（1）")
            assertContains(sample, "- `test.broken`")
            assertContains(wiki.notEditableReason(PagePaths.PACK_EMOJI).orEmpty(), "自動")
            wiki.putPage("絵文字", "宝石 :test.ruby: と :other.gem.blue: と :test.none:")
            val html = client.get("/pages/" + java.net.URLEncoder.encode("絵文字", "UTF-8")).bodyAsText()
            assertContains(html, """src="/mc/test.ruby.png"""")
            assertContains(html, """src="/mc/other.gem.blue.png"""")
            assertContains(html, ":test.none:")

            val img = client.get("/mc/test.cube.png")
            assertEquals(HttpStatusCode.OK, img.status)
            // パックが変わったら分かるように、毎回確かめさせる（同じなら 304）
            val etag = assertNotNull(img.headers[HttpHeaders.ETag])
            assertEquals(HttpStatusCode.NotModified, client.get("/mc/test.cube.png") { headers.append(HttpHeaders.IfNoneMatch, etag) }.status)
            assertEquals(HttpStatusCode.NotFound, client.get("/mc/test.broken.png").status)
            wiki.putPage("壊れ", "x :test.broken: y")
            assertContains(client.get("/pages/" + java.net.URLEncoder.encode("壊れ", "UTF-8")).bodyAsText(), "x :test.broken: y")
            assertTrue(base.resolve("wiki/pack-emoji").exists(), "絵は Wiki 側に保存する")

            val api = client.get("/api/emoji").bodyAsText()
            assertContains(api, "\"packNames\":[\"other.gem.blue\"")
            val list = client.get("/emoji").bodyAsText()
            assertContains(list, "リソースパックのアイテム")
            assertContains(list, "data-name=\"test.cube\"")

            // 同じ中身を送り直しても、置き換えない（描き直さない）
            val stored = base.resolve("wiki/downloads/main/A/main.zip")
            val stamp = stored.getLastModifiedTime()
            Thread.sleep(20)
            wiki.putDownload("A/main.zip", main.resolve("main.zip"))
            assertEquals(stamp, stored.getLastModifiedTime())

            // 配るのをやめると、その zip の絵文字も消える
            assertTrue(wiki.deleteDownload("B/event.zip"))
            repeat(250) { if (wiki.packEmoji()?.packNames() != listOf("A/main.zip") || wiki.packEmoji()?.has("test.ruby") != true) Thread.sleep(20) }
            assertFalse(wiki.packEmoji()!!.has("other.gem.blue"))
            assertTrue(wiki.packEmoji()!!.has("test.ruby"), "names=${wiki.packEmoji()!!.names()} failed=${wiki.packEmoji()!!.failedNames()} ready=${wiki.packEmoji()!!.isReady} packs=${wiki.packEmoji()!!.packNames()}")
        } finally {
            wiki.stop()
        }
    }
}
