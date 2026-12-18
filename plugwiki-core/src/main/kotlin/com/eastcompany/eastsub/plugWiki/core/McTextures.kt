package com.eastcompany.eastsub.plugWiki.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.Logger
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import java.util.zip.ZipFile
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension

/**
 * Minecraft のアイテム・ブロックの画像を、Mojang の公式配布元から取得して絵文字（`:diamond:`）に使う。
 *
 * - 起動を待たせないよう、取得は別スレッドで行う。取得が終わるまで絵文字は文字のまま表示される
 * - `<root>/<バージョン>/item` と `block` の png だけを取り出して保存し、クライアントの jar は消す
 * - 取り出し終わると `.complete` を置く。次回からはそれを見て、ダウンロードしない
 */
class McTextures(
    root: Path,
    /** Minecraft のバージョン（例: 26.3）。空なら最新のリリース */
    private val version: String,
    private val log: Logger,
) {
    val root: Path = root.toAbsolutePath().normalize()

    /** 絵文字の名前 → 画像ファイル。準備ができるまでは空 */
    @Volatile
    private var index: Map<String, Path> = emptyMap()

    @Volatile
    var resolvedVersion: String? = null
        private set

    private var thread: Thread? = null

    val isReady: Boolean get() = index.isNotEmpty()

    fun has(name: String): Boolean = name in index

    fun file(name: String): Path? = index[name]

    /** 使える絵文字の名前（名前順） */
    fun names(): List<String> = index.keys.sorted()

    /** 取り出したゲームのファイル（`models/block/block.json`、`block/stone.png` など）。リソースパックの絵文字が親モデルを探すのに使う */
    fun vanillaFile(rel: String): Path? {
        val dir = root.resolve(resolvedVersion ?: return null)
        val f = dir.resolve(rel).normalize()
        return f.takeIf { it.startsWith(dir) && it.exists() }
    }

    fun start() {
        thread = Thread({
            try {
                prepare()
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                log.warn("Minecraft の画像を用意できませんでした（絵文字は文字のまま表示されます）: {}", e.toString())
            }
        }, "PlugWiki-textures").apply { isDaemon = true; start() }
    }

    fun stop() {
        thread?.interrupt()
        thread = null
    }

    /** 保存済みならそれを読み、無ければダウンロードして取り出す */
    internal fun prepare() {
        // バージョン指定ありで保存済みなら、ネットにつながずに済ませる
        if (version.isNotBlank() && complete(version)) return load(version)

        val manifest = json(getString(MANIFEST_URL))
        val id = version.ifBlank { manifest["latest"]!!.jsonObject["release"]!!.jsonPrimitive.content }
        if (complete(id)) return load(id)

        val entry = manifest["versions"]!!.jsonArray.map { it.jsonObject }
            .firstOrNull { it["id"]!!.jsonPrimitive.content == id }
            ?: throw IllegalStateException("Mojang の配布元にバージョン $id がありません")
        val client = json(getString(entry["url"]!!.jsonPrimitive.content))["downloads"]!!.jsonObject["client"]!!.jsonObject
        val url = client["url"]!!.jsonPrimitive.content
        val sha1 = client["sha1"]!!.jsonPrimitive.content

        log.info("Minecraft {} の画像を取得しています（初回だけ、裏で行います）", id)
        val dir = root.resolve(id).createDirectories()
        // 前の版で作った絵は、作り方が変わっているかもしれないので作り直す
        for (sub in GENERATED) dir.resolve(sub).toFile().deleteRecursively()
        val jar = Files.createTempFile(dir, "client-", ".jar")
        try {
            download(url, jar)
            require(sha1Of(jar).equals(sha1, ignoreCase = true)) { "ダウンロードしたファイルが壊れています（SHA-1 が一致しません）" }
            extract(jar, dir)
        } finally {
            Files.deleteIfExists(jar)
        }
        Files.writeString(dir.resolve(COMPLETE), id)
        load(id)
    }

    private fun complete(id: String) = root.resolve(id).resolve(COMPLETE).exists()

    /**
     * 絵文字の名前 → 画像を作る。
     * 1. `items/<ID>.json`（アイテムの見た目の定義）からモデルをたどり、ゲームと同じ画像を使う（magma_block → block/magma など）
     * 2. それで見つからない名前は、画像のファイル名から探す（block は _front や _side などの面も探す）
     */
    internal fun load(id: String) {
        val dir = root.resolve(id)
        val map = HashMap<String, Path>()
        fun pngs(sub: String) = dir.resolve(sub).takeIf { it.isDirectory() }
            ?.listDirectoryEntries("*.png").orEmpty().associateBy { it.nameWithoutExtension }

        val blocks = pngs("block")
        for (suffix in BLOCK_FACES.reversed()) {
            for ((n, p) in blocks) if (n.endsWith(suffix)) map[n.removeSuffix(suffix)] = p
        }
        map.putAll(blocks)
        map.putAll(pngs("item"))

        val models = ModelResolver(dir)
        /** 立体で描くもの（ブロックなど、アイテムの絵が無いもの） */
        val solid = ArrayList<String>()
        dir.resolve("items").takeIf { it.isDirectory() }?.listDirectoryEntries("*.json").orEmpty().forEach { file ->
            val name = file.nameWithoutExtension
            try {
                val found = findModel(json(Files.readString(file))["model"] ?: return@forEach)
                if (found == null) {
                    map.remove(name)
                    return@forEach
                }
                val (model, tints, special, chest, banner) = found
                val layers = models.layers(model)
                when {
                    // チェスト: チェストの画像から立体の絵を作る
                    chest != null -> chestIcon(dir, name, chest)?.let { map[name] = it } ?: map.remove(name)
                    // 旗: 旗の画像に色を付けて、立体の絵を作る
                    banner != null -> bannerIcon(dir, name, banner)?.let { map[name] = it } ?: map.remove(name)
                    // アイテムの絵（layer0, layer1, …）。重ねて、それぞれに色を付ける（ポーションの瓶と中身など）
                    layers.isNotEmpty() ->
                        map[name] = if (layers.size == 1 && tints.getOrNull(0) == null) layers[0] else composed(dir, name, layers, tints)
                    // 盾などは特別な描き方をするので、正しい絵が作れない。文字のまま残す
                    special -> map.remove(name)
                    else -> {
                        // まずは面の画像 1 枚（立体の絵ができるまでのつなぎ。描けなかったときもこれを使う）
                        solid += name
                        val texture = models.texture(model) ?: return@forEach
                        val tint = tints.getOrNull(0)
                        map[name] = if (tint != null) tinted(dir, name, texture, tint) else texture
                    }
                }
            } catch (e: Exception) {
                log.debug("アイテムの見た目を読めませんでした: {}", name, e)
            }
        }
        index = map.filterKeys { NAME.matches(it) }
        resolvedVersion = id
        log.info("Minecraft {} の絵文字を {} 個使えます", id, index.size)

        // ブロックは、インベントリと同じ立体の絵にする（初回だけ描いて icons3d に保存。それまでは面の画像のまま）
        val icons = solidIcons(dir, solid.filter { NAME.matches(it) })
        if (icons.isNotEmpty()) index = index + icons
    }

    /** ブロックなどを立体で描いて `icons3d/` に保存する（保存済みなら描かない）。描けたものの 名前 → 画像 */
    private fun solidIcons(dir: Path, names: List<String>): Map<String, Path> {
        val out = dir.resolve("icons3d")
        // 描き方が変わっていたら描き直す
        val mark = out.resolve(".v${ItemModelRenderer.VERSION}")
        if (!mark.exists()) {
            out.toFile().deleteRecursively()
            out.createDirectories()
            Files.writeString(mark, "")
        }
        fun read(p: Path) = p.takeIf { it.exists() }?.let(Files::readAllBytes)
        val renderer = ItemModelRenderer(object : ItemModelRenderer.Assets {
            override fun itemDefinition(ns: String, id: String) = if (ns == "minecraft") read(dir.resolve("items/$id.json")) else null
            override fun model(ns: String, path: String) = if (ns == "minecraft") read(dir.resolve("models/$path.json")) else null
            override fun texture(ns: String, path: String) = if (ns == "minecraft") read(dir.resolve("$path.png")) else null
        })
        val result = HashMap<String, Path>()
        val started = System.nanoTime()
        var drawn = 0
        for (name in names) {
            if (Thread.currentThread().isInterrupted) break
            val target = out.resolve("$name.png")
            if (target.exists()) { result[name] = target; continue }
            if (out.resolve("$name.none").exists()) continue
            val img = try { renderer.render("minecraft", name) } catch (e: Exception) {
                log.debug("立体の絵を描けませんでした: {}", name, e); null
            }
            if (img == null) { Files.writeString(out.resolve("$name.none"), ""); continue }
            ImageIO.write(img, "png", target.toFile())
            result[name] = target
            drawn++
        }
        if (drawn > 0) log.info("ブロックの絵文字を {} 個、立体で描きました（{} ms）", drawn, (System.nanoTime() - started) / 1_000_000)
        return result
    }

    private data class FoundModel(
        val model: String, val tints: List<Int?>, val special: Boolean,
        val chest: String? = null,
        /** 旗の色（white など） */
        val banner: String? = null,
    )

    /**
     * アイテムの定義から、最初に出てくるモデルと色を探す。
     * 条件で見た目が変わるものは、ふだんの見た目（fallback）を先に見る（クリスマスだけのチェストや、装飾付きの防具を避ける）
     */
    private fun findModel(el: JsonElement): FoundModel? {
        when (el) {
            is JsonObject -> {
                val type = el["type"]?.jsonPrimitive?.content
                if (type == "minecraft:model" || type == "model") {
                    val model = el["model"]?.jsonPrimitive?.content ?: return null
                    val tints = (el["tints"] as? JsonArray)?.map { (it as? JsonObject)?.let(::tintColor) }.orEmpty()
                    return FoundModel(model, tints, special = false)
                }
                if (type == "minecraft:special" || type == "special") {
                    val inner = el["model"] as? JsonObject
                    val chest = inner?.takeIf { it["type"]?.jsonPrimitive?.content?.removePrefix("minecraft:") == "chest" }
                        ?.get("texture")?.jsonPrimitive?.content?.removePrefix("minecraft:")
                    val banner = inner?.takeIf { it["type"]?.jsonPrimitive?.content?.removePrefix("minecraft:") == "banner" }
                        ?.get("color")?.jsonPrimitive?.content?.removePrefix("minecraft:")
                    el["base"]?.jsonPrimitive?.content?.let { return FoundModel(it, emptyList(), special = true, chest = chest, banner = banner) }
                }
                // 表示する場所で見た目が変わるもの（槍や望遠鏡など）は、インベントリでの見た目を使う
                if (el["property"]?.jsonPrimitive?.content?.removePrefix("minecraft:") == "display_context") {
                    (el["cases"] as? JsonArray)?.map { it.jsonObject }
                        ?.firstOrNull { c -> c["when"].let { w -> (w as? JsonArray)?.any { it.jsonPrimitive.content == "gui" } ?: (w?.jsonPrimitive?.content == "gui") } }
                        ?.get("model")?.let { m -> findModel(m)?.let { return it } }
                }
                el["fallback"]?.let { fb -> findModel(fb)?.let { return it } }
                for ((key, value) in el) {
                    if (key == "tints") continue
                    findModel(value)?.let { return it }
                }
            }
            is JsonArray -> el.forEach { v -> findModel(v)?.let { return it } }
            else -> {}
        }
        return null
    }

    private fun tintColor(t: JsonObject): Int? {
        (t["value"] ?: t["default"])?.jsonPrimitive?.intOrNull?.let { return it and 0xFFFFFF }
        val type = t["type"]?.jsonPrimitive?.content.orEmpty()
        return when {
            type.endsWith("grass") -> GRASS
            type.endsWith("foliage") -> FOLIAGE
            else -> null
        }
    }

    /**
     * 色付けする画像。ゲームでは草や葉の画像は灰色で入っていて、表示するときに色を付ける。
     * 灰色の画像のときだけ色を付けたものを `tinted/` に一度だけ作る（草ブロックの側面のように最初から色の付いた画像はそのまま）
     */
    private fun tinted(dir: Path, name: String, src: Path, color: Int): Path {
        val target = dir.resolve("tinted").resolve("$name.png")
        if (target.exists()) return target
        val img = ImageIO.read(src.toFile()) ?: return src
        var gray = true
        loop@ for (y in 0 until img.height) for (x in 0 until img.width) {
            val p = img.getRGB(x, y)
            if (p ushr 24 == 0) continue
            val r = p shr 16 and 0xFF; val g = p shr 8 and 0xFF; val b = p and 0xFF
            if (maxOf(r, g, b) - minOf(r, g, b) > 8) { gray = false; break@loop }
        }
        if (!gray) return src
        val (cr, cg, cb) = Triple(color shr 16 and 0xFF, color shr 8 and 0xFF, color and 0xFF)
        val out = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val p = img.getRGB(x, y)
            val r = (p shr 16 and 0xFF) * cr / 255
            val g = (p shr 8 and 0xFF) * cg / 255
            val b = (p and 0xFF) * cb / 255
            out.setRGB(x, y, (p and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b)
        }
        target.parent.createDirectories()
        ImageIO.write(out, "png", target.toFile())
        return target
    }

    /** `entity/chest/<texture>.png` から、インベントリと同じ向きのチェストの絵を `icons/` に一度だけ作る */
    private fun chestIcon(dir: Path, name: String, texture: String): Path? {
        val target = dir.resolve("icons").resolve("$name.png")
        if (target.exists()) return target
        if (!NAME.matches(texture)) return null
        val src = dir.resolve("entity/chest/$texture.png").takeIf { it.exists() } ?: return null
        val img = ImageIO.read(src.toFile()) ?: return null
        target.parent.createDirectories()
        ImageIO.write(ChestIcon.render(img), "png", target.toFile())
        return target
    }

    /** `entity/banner/banner_base.png` と `base.png` から、インベントリと同じ向きの旗の絵を `icons/` に一度だけ作る */
    private fun bannerIcon(dir: Path, name: String, color: String): Path? {
        val target = dir.resolve("icons").resolve("$name.png")
        if (target.exists()) return target
        val rgb = BannerIcon.COLORS[color] ?: return null
        val base = dir.resolve("entity/banner/banner_base.png").takeIf { it.exists() }?.let { ImageIO.read(it.toFile()) } ?: return null
        val mask = dir.resolve("entity/banner/base.png").takeIf { it.exists() }?.let { ImageIO.read(it.toFile()) } ?: return null
        target.parent.createDirectories()
        ImageIO.write(BannerIcon.render(BannerIcon.texture(base, mask, rgb)), "png", target.toFile())
        return target
    }

    /** レイヤーを下から重ね、tints[i] の色を i 番目のレイヤーに掛けた画像を `composed/` に一度だけ作る */
    private fun composed(dir: Path, name: String, layers: List<Path>, tints: List<Int?>): Path {
        val target = dir.resolve("composed").resolve("$name.png")
        if (target.exists()) return target
        val images = layers.map { ImageIO.read(it.toFile()) ?: return layers[0] }
        val w = images.maxOf { it.width }
        val h = images.maxOf { it.height }
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        images.forEachIndexed { i, img ->
            val tint = tints.getOrNull(i)
            for (y in 0 until minOf(h, img.height)) for (x in 0 until minOf(w, img.width)) {
                var p = img.getRGB(x, y)
                val a = p ushr 24
                if (a == 0) continue
                if (tint != null) {
                    val r = (p shr 16 and 0xFF) * (tint shr 16 and 0xFF) / 255
                    val g = (p shr 8 and 0xFF) * (tint shr 8 and 0xFF) / 255
                    val b = (p and 0xFF) * (tint and 0xFF) / 255
                    p = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
                out.setRGB(x, y, if (a == 255) p else blend(out.getRGB(x, y), p))
            }
        }
        target.parent.createDirectories()
        ImageIO.write(out, "png", target.toFile())
        return target
    }

    /** 半透明のピクセルを下に重ねる */
    private fun blend(dst: Int, src: Int): Int {
        val sa = (src ushr 24) / 255.0
        val da = (dst ushr 24) / 255.0
        val oa = sa + da * (1 - sa)
        if (oa == 0.0) return 0
        fun ch(shift: Int) = (((src shr shift and 0xFF) * sa + (dst shr shift and 0xFF) * da * (1 - sa)) / oa).toInt()
        return ((oa * 255).toInt() shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** モデル（親をたどる）から、絵文字に使う画像を 1 枚選ぶ */
    private inner class ModelResolver(private val dir: Path) {
        private val cache = HashMap<String, Map<String, String>>()

        /** アイテムの絵のレイヤー（layer0, layer1, …）。ブロックのモデルなら空 */
        fun layers(model: String): List<Path> {
            val textures = textures(model, 0)
            return generateSequence(0) { it + 1 }.take(10)
                .map { textures["layer$it"] }
                .takeWhile { it != null }
                .mapNotNull { fileOf(resolve(textures, it)) }
                .toList()
        }

        private fun resolve(textures: Map<String, String>, ref: String?, depth: Int = 0): String? = when {
            ref == null || depth > 10 -> null
            ref.startsWith("#") -> resolve(textures, textures[ref.substring(1)], depth + 1)
            else -> ref
        }

        private fun fileOf(ref: String?): Path? {
            val path = ref?.substringAfter(':') ?: return null
            return dir.resolve("$path.png").takeIf { PATH.matches(path) && it.exists() }
        }

        fun texture(model: String): Path? {
            val textures = textures(model, 0)
            fun resolve(ref: String?) = resolve(textures, ref)
            val candidates = TEXTURE_KEYS.map { textures[it] } + textures.values
            for (ref in candidates) {
                val path = resolve(ref)?.substringAfter(':') ?: continue
                val file = dir.resolve("$path.png")
                if (PATH.matches(path) && file.exists()) return file
            }
            return null
        }

        /** 親のモデルから順に重ねた textures */
        private fun textures(model: String, depth: Int): Map<String, String> = cache.getOrPut(model) {
            val path = model.substringAfter(':')
            val file = dir.resolve("models").resolve("$path.json")
            if (depth > 20 || !PATH.matches(path) || !file.exists()) return@getOrPut emptyMap()
            val obj = json(Files.readString(file))
            val parent = obj["parent"]?.jsonPrimitive?.content?.let { textures(it, depth + 1) }.orEmpty()
            val own = (obj["textures"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content }.orEmpty()
            parent + own
        }
    }

    private fun extract(jar: Path, dir: Path) {
        ZipFile(jar.toFile()).use { zip ->
            for (e in zip.entries()) {
                val rel = EXTRACT.matchEntire(e.name)?.groupValues?.get(1)?.removePrefix("textures/") ?: continue
                val target = dir.resolve(rel).normalize()
                if (!target.startsWith(dir)) continue
                target.parent.createDirectories()
                zip.getInputStream(e).use { Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING) }
            }
        }
    }

    private val http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    private fun request(url: String) = HttpRequest.newBuilder(URI.create(url))
        .timeout(Duration.ofMinutes(5))
        .header("User-Agent", "PlugWiki/1.0 (textures)")
        .build()

    private fun getString(url: String): String {
        val res = http.send(request(url), HttpResponse.BodyHandlers.ofString())
        check(res.statusCode() == 200) { "HTTP ${res.statusCode()}: $url" }
        return res.body()
    }

    private fun download(url: String, to: Path) {
        val res = http.send(request(url), HttpResponse.BodyHandlers.ofFile(to))
        check(res.statusCode() == 200) { "HTTP ${res.statusCode()}: $url" }
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun sha1Of(file: Path): String {
        val md = MessageDigest.getInstance("SHA-1")
        Files.newInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
        /** 取り出し終わった印。取り出す中身を変えたら名前を変えて、取り直させる */
        private const val COMPLETE = ".complete-v4"

        /** 取り出すもの: 画像（item / block / チェスト / 旗）、アイテムの見た目の定義、モデル */
        private val EXTRACT = Regex("""assets/minecraft/((?:textures/)?(?:item|block|entity/chest|entity/banner)/[a-z0-9_]+\.png|items/[a-z0-9_]+\.json|models/(?:item|block)/[a-z0-9_/]+\.json)""")

        /** こちらで作った絵の置き場所（取り直すときに消す） */
        private val GENERATED = listOf("tinted", "composed", "icons", "icons3d")

        private val PATH = Regex("""(?:item|block)/[a-z0-9_/]+""")

        /** 絵文字の名前に使える文字 */
        val NAME = Regex("[a-z0-9_]+")

        private const val GRASS = 0x91BD59
        private const val FOLIAGE = 0x77AB2F

        /** モデルの textures から画像を選ぶ順（アイテムの絵 → ブロックの側面 → …） */
        private val TEXTURE_KEYS = listOf(
            "layer0", "all", "side", "front", "texture", "wall", "cross", "plant", "pattern", "top", "up", "end", "particle",
        )

        /** ブロックの面の画像。前にあるものほど優先する（ファイル名で探すとき用） */
        private val BLOCK_FACES = listOf("_front", "_side", "_top", "_0")
    }
}
