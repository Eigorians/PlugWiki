package com.eastcompany.eastsub.plugWiki.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/** JSON を読む（先頭の BOM は無視する。メモ帳などで保存したファイルに付いていることがある） */
private fun parseJson(bytes: ByteArray) = Json.parseToJsonElement(bytes.decodeToString().removePrefix("\uFEFF"))

/**
 * アイテムの見た目の定義（items フォルダの JSON）とモデル（models フォルダの JSON）から、インベントリと同じような絵を描く。
 *
 * - 平らなアイテム（item/generated など、`elements` が無いもの）: layer0, layer1, … の画像を重ねる
 * - 立体のモデル（Blockbench などで作った `elements`）: 箱を `display.gui` の向きで描く。
 *   1 ピクセルずつ奥行きを比べて描くので、箱が重なったり食い込んだりしていても正しく描ける。
 *   64×64 の絵を 2 倍の大きさで描いて縮めるだけなので、要素が数百あっても軽い
 *
 * ゲームのプログラムが特別に描くもの（盾など、`builtin/entity`）は描けない（null）。
 */
internal class ItemModelRenderer(private val assets: Assets) {
    interface Assets {
        fun itemDefinition(ns: String, id: String): ByteArray?
        fun model(ns: String, path: String): ByteArray?
        fun texture(ns: String, path: String): ByteArray?
    }

    /** [case] を指定すると、custom_model_data の文字がそれのときの見た目を描く（[customModelDataCases]） */
    fun render(ns: String, id: String, case: String? = null): BufferedImage? {
        val def = assets.itemDefinition(ns, id)?.let { parseJson(it) } ?: return null
        var top = (def as? JsonObject)?.get("model") ?: return null
        if (case != null) top = caseModel(top, case) ?: return null
        val picks = pickModels(top)
        // composite（複数のモデルを重ねるもの）は、描けたものを順に重ねる
        val layers = picks.mapNotNull { p -> resolveModel(p.ref)?.let { m -> if (m.elements != null) render3d(m, p.tints) else render2d(m, p.tints) } }
        if (layers.size <= 1) return layers.firstOrNull()
        val size = layers.maxOf { maxOf(it.width, it.height) }
        val out = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        for (l in layers) g.drawImage(l, 0, 0, size, size, null)
        g.dispose()
        return out
    }

    // ---- アイテムの定義からモデルを選ぶ ----

    /**
     * 描くモデル（重ねる順）。条件で見た目が変わるものは、インベントリでの見た目か、ふだんの見た目（fallback / 最初の候補）を使う。
     * composite は全部のモデルを重ねる
     */
    private class Pick(val ref: String, val tints: List<Int?>)

    private fun pickModels(el: JsonElement): List<Pick> {
        val o = el as? JsonObject ?: return emptyList()
        val type = o["type"]?.jsonPrimitive?.content?.removePrefix("minecraft:")
        when (type) {
            "model" -> return listOfNotNull(o["model"]?.jsonPrimitive?.content?.let { ref ->
                Pick(ref, (o["tints"] as? JsonArray).orEmpty().map { (it as? JsonObject)?.let(::tintColor) })
            })
            "special" -> return listOfNotNull(o["base"]?.jsonPrimitive?.content?.let { Pick(it, emptyList()) })
            "composite" -> return (o["models"] as? JsonArray).orEmpty().flatMap(::pickModels)
        }
        fun first(list: List<JsonElement?>): List<Pick>? = list.firstNotNullOfOrNull { e -> e?.let(::pickModels)?.takeIf { it.isNotEmpty() } }
        // インベントリでの見た目があれば、それを使う
        if (o["property"]?.jsonPrimitive?.content?.removePrefix("minecraft:") == "display_context") {
            (o["cases"] as? JsonArray)?.map { it.jsonObject }
                ?.firstOrNull { c -> c["when"].let { w -> (w as? JsonArray)?.any { it.jsonPrimitive.content == "gui" } ?: (w?.jsonPrimitive?.content == "gui") } }
                ?.get("model")?.let(::pickModels)?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        first(listOf("fallback", "on_false", "on_true").map { o[it] })?.let { return it }
        first((o["cases"] as? JsonArray).orEmpty().map { (it as? JsonObject)?.get("model") })?.let { return it }
        first((o["entries"] as? JsonArray).orEmpty().map { (it as? JsonObject)?.get("model") })?.let { return it }
        return emptyList()
    }

    /**
     * 色付け（tints）の色。決まった色（constant）か、ふだんの色（default）。草や葉は、平原の色。
     * 分からないものは null（色を付けない）
     */
    private fun tintColor(t: JsonObject): Int? {
        (t["value"] ?: t["default"])?.let { v ->
            (v as? JsonPrimitive)?.intOrNull?.let { return it and 0xFFFFFF }
            (v as? JsonArray)?.mapNotNull { it.jsonPrimitive.doubleOrNull }?.takeIf { it.size >= 3 }?.let { (r, g, b) ->
                return ((r * 255).roundToInt() shl 16) or ((g * 255).roundToInt() shl 8) or (b * 255).roundToInt()
            }
        }
        val type = t["type"]?.jsonPrimitive?.content.orEmpty().removePrefix("minecraft:")
        return when (type) {
            "grass" -> GRASS
            "foliage", "dry_foliage" -> FOLIAGE
            else -> null
        }
    }

    // ---- モデルを親までたどってまとめる ----

    private class Model(
        val textures: Map<String, String>,
        val elements: JsonArray?,
        val gui: JsonObject?,
        val guiLight: String?,
        val textureSize: Pair<Double, Double>,
    )

    private fun resolveModel(ref: String): Model? {
        val textures = HashMap<String, String>()
        var elements: JsonArray? = null
        var gui: JsonObject? = null
        var guiLight: String? = null
        var textureSize: Pair<Double, Double>? = null
        var current: String? = ref
        var depth = 0
        while (current != null && depth++ < 16) {
            val (ns, path) = split(current)
            if (ns == "minecraft" && path.startsWith("builtin/")) {
                if (path == "builtin/entity") return null // ゲームのプログラムが描くもの
                break // builtin/generated: 平らなアイテム
            }
            val json = assets.model(ns, path)?.let { parseJson(it).jsonObject }
                ?: if (gui == null && ns == "minecraft" && path == "block/block") {
                    // ゲームの画像を取っていない（mc-emoji: false）ときの、普通のブロックの向き
                    gui = DEFAULT_BLOCK_GUI; break
                } else break
            (json["textures"] as? JsonObject)?.forEach { (k, v) ->
                // "#0" や "ns:path" のほか、{"sprite": "ns:path", "force_translucent": true} の形もある
                val ref = (v as? JsonObject)?.get("sprite")?.jsonPrimitive?.content ?: (v as? JsonPrimitive)?.content
                if (ref != null) textures.putIfAbsent(k, ref)
            }
            if (elements == null) elements = json["elements"] as? JsonArray
            if (gui == null) gui = (json["display"] as? JsonObject)?.get("gui") as? JsonObject
            if (guiLight == null) guiLight = json["gui_light"]?.jsonPrimitive?.content
            if (textureSize == null) (json["texture_size"] as? JsonArray)?.let { ts ->
                textureSize = ts[0].jsonPrimitive.doubleOrNull!! to ts[1].jsonPrimitive.doubleOrNull!!
            }
            current = json["parent"]?.jsonPrimitive?.content
        }
        return Model(textures, elements, gui, guiLight, textureSize ?: (16.0 to 16.0))
    }

    private fun texture(model: Model, ref: String?): BufferedImage? {
        var r = ref ?: return null
        var guard = 0
        while (r.startsWith("#") && guard++ < 16) r = model.textures[r.substring(1)] ?: return null
        val (ns, path) = split(r)
        return textureCache.getOrPut("$ns:$path") {
            assets.texture(ns, path)?.let { ImageIO.read(ByteArrayInputStream(it)) }?.let(::firstFrame)
        }
    }

    private val textureCache = HashMap<String, BufferedImage?>()

    /** 動くテクスチャ（縦に何コマも並んだ画像）は最初のコマだけ使う */
    private fun firstFrame(img: BufferedImage): BufferedImage =
        if (img.height > img.width && img.height % img.width == 0) img.getSubimage(0, 0, img.width, img.width) else img

    // ---- 平らなアイテム ----

    private fun render2d(model: Model, tints: List<Int?> = emptyList()): BufferedImage? {
        val layers = generateSequence(0) { it + 1 }.map { model.textures["layer$it"] }.takeWhile { it != null }
            .mapIndexedNotNull { i, ref -> texture(model, ref)?.let { tint(it, tints.getOrNull(i)) } }.toList()
        if (layers.isEmpty()) return null
        val size = layers.maxOf { maxOf(it.width, it.height) }.coerceAtLeast(16)
        val out = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        for (l in layers) g.drawImage(l, 0, 0, size, size, null)
        g.dispose()
        return out
    }

    /** 色を掛けた画像（ゲームと同じく、元の色 × 色付けの色） */
    private fun tint(img: BufferedImage, color: Int?): BufferedImage {
        if (color == null) return img
        val out = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until img.height) for (x in 0 until img.width) out.setRGB(x, y, multiply(img.getRGB(x, y), color))
        return out
    }

    private fun multiply(argb: Int, color: Int): Int {
        val r = (argb shr 16 and 0xFF) * (color shr 16 and 0xFF) / 255
        val g = (argb shr 8 and 0xFF) * (color shr 8 and 0xFF) / 255
        val b = (argb and 0xFF) * (color and 0xFF) / 255
        return (argb and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
    }

    // ---- 立体のモデル ----

    private class Face(
        /** 左上・右上・左下の角（画面上: x, y, 奥行き） */
        val p0: DoubleArray, val p1: DoubleArray, val p3: DoubleArray,
        /** 左上・右上・左下の角のテクスチャの位置（0〜1） */
        val t0: DoubleArray, val t1: DoubleArray, val t3: DoubleArray,
        val tex: BufferedImage,
        val light: Double,
        /** 色付けの色（無ければ null） */
        val tint: Int?,
    )

    private fun render3d(model: Model, tints: List<Int?> = emptyList()): BufferedImage? {
        val gui = model.gui
        val rot = gui?.get("rotation")?.let(::vec) ?: doubleArrayOf(0.0, 0.0, 0.0)
        val trans = gui?.get("translation")?.let(::vec) ?: doubleArrayOf(0.0, 0.0, 0.0)
        val scale = gui?.get("scale")?.let(::vec) ?: doubleArrayOf(1.0, 1.0, 1.0)
        val sideLight = model.guiLight != "front"
        val (tw, th) = model.textureSize

        // インベントリの 1 マス（16×16）を、SS 倍の大きさの絵に描く
        val px = (SIZE * SS) / 16.0
        fun transform(v: DoubleArray): DoubleArray {
            // ゲームと同じ順: 真ん中に寄せる → 大きさ → 回転（X・Y・Z） → 位置
            var x = (v[0] - 8) * scale[0]; var y = (v[1] - 8) * scale[1]; var z = (v[2] - 8) * scale[2]
            val (ax, ay, az) = Triple(Math.toRadians(rot[0]), Math.toRadians(rot[1]), Math.toRadians(rot[2]))
            // Z
            run { val nx = x * cos(az) - y * sin(az); val ny = x * sin(az) + y * cos(az); x = nx; y = ny }
            // Y
            run { val nx = x * cos(ay) + z * sin(ay); val nz = -x * sin(ay) + z * cos(ay); x = nx; z = nz }
            // X
            run { val ny = y * cos(ax) - z * sin(ax); val nz = y * sin(ax) + z * cos(ax); y = ny; z = nz }
            x += trans[0]; y += trans[1]; z += trans[2]
            return doubleArrayOf(SIZE * SS / 2.0 + x * px, SIZE * SS / 2.0 - y * px, z)
        }

        val faces = ArrayList<Face>()
        for (el in model.elements!!) {
            val e = el as? JsonObject ?: continue
            val from = e["from"]?.let(::vec) ?: continue
            val to = e["to"]?.let(::vec) ?: continue
            val rotation = e["rotation"] as? JsonObject
            val shade = e["shade"]?.jsonPrimitive?.booleanOrNull != false
            val facesJson = e["faces"] as? JsonObject ?: continue
            for ((dir, fj) in facesJson) {
                val f = fj as? JsonObject ?: continue
                val tex = texture(model, f["texture"]?.jsonPrimitive?.content) ?: continue
                val corners = corners(dir, from, to) ?: continue
                val uv = f["uv"]?.let(::vec) ?: defaultUv(dir, from, to)
                // uv は 0〜texture_size。左上・右上・右下・左下の順。rotation で回す
                val uvs = listOf(
                    doubleArrayOf(uv[0] / tw, uv[1] / th), doubleArrayOf(uv[2] / tw, uv[1] / th),
                    doubleArrayOf(uv[2] / tw, uv[3] / th), doubleArrayOf(uv[0] / tw, uv[3] / th),
                )
                val r = ((f["rotation"]?.jsonPrimitive?.doubleOrNull ?: 0.0) / 90).roundToInt().mod(4)
                val rotated = List(4) { uvs[(it + r) % 4] }
                val world = corners.map { c -> rotation?.let { rotate(c, it) } ?: c }
                val s = world.map(::transform)
                // 裏を向いている面は描かない（表を向いていれば、画面上で 左上→右上 が右、左上→左下 が下に並ぶ）
                val cross = (s[1][0] - s[0][0]) * (s[3][1] - s[0][1]) - (s[1][1] - s[0][1]) * (s[3][0] - s[0][0])
                if (cross <= 0) continue
                val light = if (!shade) 1.0 else if (sideLight) sideLight(dir) else 1.0
                val tint = f["tintindex"]?.jsonPrimitive?.intOrNull?.let { tints.getOrNull(it) }
                faces += Face(s[0], s[1], s[3], rotated[0], rotated[1], rotated[3], tex, light, tint)
            }
        }
        if (faces.isEmpty()) return null

        // 1 ピクセルずつ奥行きを比べて描く
        val w = SIZE * SS
        val color = IntArray(w * w)
        val depth = DoubleArray(w * w) { Double.NEGATIVE_INFINITY }
        for (f in faces) raster(f, w, color, depth)

        // はみ出すほど大きいモデルは、収まるように縮める
        val img = BufferedImage(w, w, BufferedImage.TYPE_INT_ARGB)
        img.setRGB(0, 0, w, w, color, 0, w)
        return downscale(img)
    }

    private fun raster(f: Face, w: Int, color: IntArray, depth: DoubleArray) {
        val ux = f.p1[0] - f.p0[0]; val uy = f.p1[1] - f.p0[1]
        val vx = f.p3[0] - f.p0[0]; val vy = f.p3[1] - f.p0[1]
        val det = ux * vy - uy * vx
        if (kotlin.math.abs(det) < 1e-9) return
        val xs = doubleArrayOf(f.p0[0], f.p1[0], f.p3[0], f.p1[0] + vx)
        val ys = doubleArrayOf(f.p0[1], f.p1[1], f.p3[1], f.p1[1] + vy)
        val minX = floor(xs.min()).toInt().coerceAtLeast(0); val maxX = floor(xs.max()).toInt().coerceAtMost(w - 1)
        val minY = floor(ys.min()).toInt().coerceAtLeast(0); val maxY = floor(ys.max()).toInt().coerceAtMost(w - 1)
        val tw = f.tex.width; val th = f.tex.height
        for (y in minY..maxY) for (x in minX..maxX) {
            val dx = x + 0.5 - f.p0[0]; val dy = y + 0.5 - f.p0[1]
            val s = (dx * vy - dy * vx) / det
            val t = (ux * dy - uy * dx) / det
            if (s < 0 || s > 1 || t < 0 || t > 1) continue
            val z = f.p0[2] + s * (f.p1[2] - f.p0[2]) + t * (f.p3[2] - f.p0[2])
            val i = y * w + x
            if (z <= depth[i]) continue
            val u = f.t0[0] + s * (f.t1[0] - f.t0[0]) + t * (f.t3[0] - f.t0[0])
            val v = f.t0[1] + s * (f.t1[1] - f.t0[1]) + t * (f.t3[1] - f.t0[1])
            var argb = f.tex.getRGB((u * tw).toInt().coerceIn(0, tw - 1), (v * th).toInt().coerceIn(0, th - 1))
            if (f.tint != null) argb = multiply(argb, f.tint)
            if (argb ushr 24 < 26) continue // 透明なところは描かない（奥が見える）
            depth[i] = z
            fun ch(shift: Int) = ((argb shr shift and 0xFF) * f.light).roundToInt().coerceIn(0, 255)
            color[i] = (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }

    /** SS 倍で描いた絵を、収まるように縮めながら SIZE にする（ふちが滑らかになる） */
    private fun downscale(big: BufferedImage): BufferedImage {
        val w = big.width
        var minX = w; var minY = w; var maxX = -1; var maxY = -1
        for (y in 0 until w) for (x in 0 until w) if (big.getRGB(x, y) ushr 24 != 0) {
            minX = minOf(minX, x); maxX = maxOf(maxX, x); minY = minOf(minY, y); maxY = maxOf(maxY, y)
        }
        val out = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB)
        if (maxX < 0) return out
        val g = out.createGraphics()
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY)
        // 絵の中に収まっていればそのままの位置・大きさ、はみ出していれば全体が入るように縮めて真ん中に置く
        if (minX >= 0 && minY >= 0 && maxX < w && maxY < w && (maxX - minX) < w && (maxY - minY) < w &&
            !(minX == 0 || minY == 0 || maxX == w - 1 || maxY == w - 1)
        ) {
            g.drawImage(big, 0, 0, SIZE, SIZE, null)
        } else {
            val bw = maxX - minX + 1; val bh = maxY - minY + 1
            val k = SIZE.toDouble() / maxOf(bw, bh)
            val dw = (bw * k).roundToInt(); val dh = (bh * k).roundToInt()
            g.drawImage(big, (SIZE - dw) / 2, (SIZE - dh) / 2, (SIZE - dw) / 2 + dw, (SIZE - dh) / 2 + dh, minX, minY, maxX + 1, maxY + 1, null)
        }
        g.dispose()
        return out
    }

    /** 箱の面の角（左上・右上・右下・左下。面を外から見た向き） */
    private fun corners(dir: String, a: DoubleArray, b: DoubleArray): List<DoubleArray>? {
        val (x1, y1, z1) = Triple(a[0], a[1], a[2]); val (x2, y2, z2) = Triple(b[0], b[1], b[2])
        fun p(x: Double, y: Double, z: Double) = doubleArrayOf(x, y, z)
        return when (dir) {
            "north" -> listOf(p(x2, y2, z1), p(x1, y2, z1), p(x1, y1, z1), p(x2, y1, z1))
            "south" -> listOf(p(x1, y2, z2), p(x2, y2, z2), p(x2, y1, z2), p(x1, y1, z2))
            "west" -> listOf(p(x1, y2, z1), p(x1, y2, z2), p(x1, y1, z2), p(x1, y1, z1))
            "east" -> listOf(p(x2, y2, z2), p(x2, y2, z1), p(x2, y1, z1), p(x2, y1, z2))
            "up" -> listOf(p(x1, y2, z1), p(x2, y2, z1), p(x2, y2, z2), p(x1, y2, z2))
            "down" -> listOf(p(x1, y1, z2), p(x2, y1, z2), p(x2, y1, z1), p(x1, y1, z1))
            else -> null
        }
    }

    /** uv が書かれていない面の、ゲームと同じ決め方 */
    private fun defaultUv(dir: String, a: DoubleArray, b: DoubleArray): DoubleArray = when (dir) {
        "north" -> doubleArrayOf(16 - b[0], 16 - b[1], 16 - a[0], 16 - a[1])
        "south" -> doubleArrayOf(a[0], 16 - b[1], b[0], 16 - a[1])
        "west" -> doubleArrayOf(a[2], 16 - b[1], b[2], 16 - a[1])
        "east" -> doubleArrayOf(16 - b[2], 16 - b[1], 16 - a[2], 16 - a[1])
        "up" -> doubleArrayOf(a[0], a[2], b[0], b[2])
        else -> doubleArrayOf(a[0], 16 - b[2], b[0], 16 - a[2])
    }

    /** 箱の回転（rotation: origin, axis, angle, rescale） */
    private fun rotate(p: DoubleArray, r: JsonObject): DoubleArray {
        val origin = r["origin"]?.let(::vec) ?: doubleArrayOf(8.0, 8.0, 8.0)
        val angle = Math.toRadians(r["angle"]?.jsonPrimitive?.doubleOrNull ?: 0.0)
        val rescale = r["rescale"]?.jsonPrimitive?.booleanOrNull == true
        val k = if (rescale && cos(angle) != 0.0) 1 / cos(angle) else 1.0
        var x = p[0] - origin[0]; var y = p[1] - origin[1]; var z = p[2] - origin[2]
        when (r["axis"]?.jsonPrimitive?.content) {
            "x" -> { val ny = y * cos(angle) - z * sin(angle); val nz = y * sin(angle) + z * cos(angle); y = ny * k; z = nz * k }
            "y" -> { val nx = x * cos(angle) + z * sin(angle); val nz = -x * sin(angle) + z * cos(angle); x = nx * k; z = nz * k }
            "z" -> { val nx = x * cos(angle) - y * sin(angle); val ny = x * sin(angle) + y * cos(angle); x = nx * k; y = ny * k }
        }
        return doubleArrayOf(x + origin[0], y + origin[1], z + origin[2])
    }

    /** ブロックの面の明るさ（ゲームのインベントリに近い） */
    private fun sideLight(dir: String) = when (dir) {
        "up" -> 1.0
        "north", "south" -> 0.8
        "east", "west" -> 0.6
        else -> 0.5
    }

    private fun vec(e: JsonElement): DoubleArray = e.jsonArray.map { (it as JsonPrimitive).doubleOrNull ?: 0.0 }.toDoubleArray()

    private fun split(ref: String): Pair<String, String> {
        val i = ref.indexOf(':')
        return if (i < 0) "minecraft" to ref else ref.substring(0, i) to ref.substring(i + 1)
    }

    companion object {
        /** 見た目を custom_model_data の文字（strings）で分けている select か */
        private fun isCustomModelDataSelect(o: JsonObject?): Boolean =
            o != null && o["type"]?.jsonPrimitive?.content?.removePrefix("minecraft:") == "select" &&
                o["property"]?.jsonPrimitive?.content?.removePrefix("minecraft:") == "custom_model_data"

        private fun whenValues(c: JsonObject): List<String> = when (val w = c["when"]) {
            is JsonArray -> w.mapNotNull { (it as? JsonPrimitive)?.content }
            is JsonPrimitive -> listOf(w.content)
            else -> emptyList()
        }

        /**
         * アイテムの定義の一番上が custom_model_data の文字で見た目を分けているとき、その文字の一覧（書いてある順）。
         * そうでなければ空。2 段目より下の分け方（バッジなど）は、ふだんの見た目で描くので数えない
         */
        fun customModelDataCases(definition: ByteArray): List<String> {
            val top = ((parseJson(definition) as? JsonObject)?.get("model") as? JsonObject)?.takeIf(::isCustomModelDataSelect) ?: return emptyList()
            return (top["cases"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.flatMap(::whenValues).distinct()
        }

        /** 一番上の分け方で、文字が [case] のときのモデル */
        private fun caseModel(top: JsonElement, case: String): JsonElement? {
            val o = (top as? JsonObject)?.takeIf(::isCustomModelDataSelect) ?: return null
            return (o["cases"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.firstOrNull { case in whenValues(it) }?.get("model")
        }

        const val SIZE = 64
        private const val SS = 2

        /** 普通のブロック（block/block.json）のインベントリでの向き */
        /** 描き方を変えたら上げる（保存した絵を描き直させる。ゲームの絵文字とリソースパックの絵文字の両方） */
        const val VERSION = 3

        /** 平原の草と葉の色（色付けの色が場所で変わるもの） */
        const val GRASS = 0x91BD59
        const val FOLIAGE = 0x77AB2F

        private val DEFAULT_BLOCK_GUI: JsonObject = Json.parseToJsonElement(
            """{"rotation":[30,225,0],"translation":[0,0,0],"scale":[0.625,0.625,0.625]}""",
        ).jsonObject
    }
}
