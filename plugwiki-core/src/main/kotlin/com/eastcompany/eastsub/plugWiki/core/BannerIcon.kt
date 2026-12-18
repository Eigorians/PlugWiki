package com.eastcompany.eastsub.plugWiki.core

import java.awt.Color
import java.awt.Polygon
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 旗（banner）の絵文字を、旗の画像（textures/entity/banner の banner_base.png と base.png）から
 * インベントリと同じ向きの立体の絵として描く。
 *
 * 旗はゲームのプログラムが箱を組み合わせて描くので、アイテムの画像が無い。ゲームの形
 * （棒 2×42×2、上の横棒 20×2×2、布 20×40×1。布は棒の手前に下がる）をそのまま箱にして、
 * インベントリでの向き（template_banner.json の display.gui: 横に 30 度・縦に 20 度回す）で描く。
 * 布の色は、base.png（布の形の型）に染料の色を掛けて banner_base.png に重ねる（ゲームと同じ）。
 */
internal object BannerIcon {
    const val SIZE = 64

    /** 染料の色（ゲームの DyeColor と同じ） */
    val COLORS: Map<String, Int> = mapOf(
        "white" to 0xF9FFFE, "orange" to 0xF9801D, "magenta" to 0xC74EBD, "light_blue" to 0x3AB3DA,
        "yellow" to 0xFED83D, "lime" to 0x80C71F, "pink" to 0xF38BAA, "gray" to 0x474F52,
        "light_gray" to 0x9D9D97, "cyan" to 0x169C9C, "purple" to 0x8932B8, "blue" to 0x3C44AA,
        "brown" to 0x835432, "green" to 0x5E7C16, "red" to 0xB02E26, "black" to 0x1D1D21,
    )

    /** 布の画像を作る（banner_base に、染料の色を掛けた base を重ねる） */
    fun texture(bannerBase: BufferedImage, baseMask: BufferedImage, color: Int): BufferedImage {
        val w = bannerBase.width
        val h = bannerBase.height
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val sx = baseMask.width.toDouble() / w
        val sy = baseMask.height.toDouble() / h
        val (cr, cg, cb) = Triple(color shr 16 and 0xFF, color shr 8 and 0xFF, color and 0xFF)
        for (y in 0 until h) for (x in 0 until w) {
            val dst = bannerBase.getRGB(x, y)
            val m = baseMask.getRGB((x * sx).toInt().coerceIn(0, baseMask.width - 1), (y * sy).toInt().coerceIn(0, baseMask.height - 1))
            val a = (m ushr 24) / 255.0
            if (a <= 0.0) {
                out.setRGB(x, y, dst)
                continue
            }
            // 型の明るさ（灰色）に染料の色を掛けて、下の画像に重ねる
            fun ch(shift: Int, c: Int): Int {
                val top = (m shr shift and 0xFF) * c / 255
                return (top * a + (dst shr shift and 0xFF) * (1 - a)).roundToInt().coerceIn(0, 255)
            }
            val alpha = max(dst ushr 24, m ushr 24)
            out.setRGB(x, y, (alpha shl 24) or (ch(16, cr) shl 16) or (ch(8, cg) shl 8) or ch(0, cb))
        }
        return out
    }

    /** 旗の箱（x: 右、y: 上、z: 手前。ゲームのモデルを上下・前後に裏返した向き＝アイテムとして表示する向き） */
    private val BOXES = listOf(
        BoxModel.Box(u = 44, v = 0, x = -1.0, y = 0.0, z = -1.0, w = 2, h = 42, d = 2),   // 棒
        BoxModel.Box(u = 0, v = 42, x = -10.0, y = 42.0, z = -1.0, w = 20, h = 2, d = 2), // 上の横棒
        BoxModel.Box(u = 0, v = 0, x = -10.0, y = 4.0, z = 1.0, w = 20, h = 40, d = 1),   // 布
    )

    fun render(texture: BufferedImage): BufferedImage = BoxModel.render(texture, BOXES, rotX = 30.0, rotY = 20.0, size = SIZE)
}

/**
 * 箱を組み合わせたモデル（ゲームのエンティティのモデル）を、斜めから見た絵にする。
 * 箱の面は、ゲームと同じ展開図（左上 (u, v)、幅 w・高さ h・奥行き d）からテクスチャを取る。
 */
internal object BoxModel {
    class Box(val u: Int, val v: Int, val x: Double, val y: Double, val z: Double, val w: Int, val h: Int, val d: Int)

    private class Face(
        val u: Int, val v: Int, val tw: Int, val th: Int,
        /** テクスチャの左上・右上・左下の角（3 次元） */
        val tl: DoubleArray, val tr: DoubleArray, val bl: DoubleArray,
        val normal: DoubleArray,
    )

    /**
     * @param rotX 横軸の回転（度。上から見下ろす角度）
     * @param rotY 縦軸の回転（度）
     */
    fun render(texture: BufferedImage, boxes: List<Box>, rotX: Double, rotY: Double, size: Int): BufferedImage {
        val scale = texture.width / 64.0 // 64×64 でない画像（リソースパック由来など）
        val ax = Math.toRadians(rotX)
        val ay = Math.toRadians(rotY)
        fun rotate(p: DoubleArray): DoubleArray {
            val x1 = p[0] * cos(ay) + p[2] * sin(ay)
            val z1 = -p[0] * sin(ay) + p[2] * cos(ay)
            val y2 = p[1] * cos(ax) - z1 * sin(ax)
            val z2 = p[1] * sin(ax) + z1 * cos(ax)
            return doubleArrayOf(x1, y2, z2)
        }

        // 見える面（手前を向いている面）を、奥から順に並べる
        val faces = boxes.flatMap(::faces)
            .map { f -> f to rotate(f.normal) }
            .filter { (_, n) -> n[2] > 1e-6 }
            .map { (f, n) ->
                val c = rotate(doubleArrayOf((f.tr[0] + f.bl[0]) / 2, (f.tr[1] + f.bl[1]) / 2, (f.tr[2] + f.bl[2]) / 2))
                Triple(f, n, c[2])
            }
            .sortedBy { it.third }

        // 絵の大きさに収まるように、全体の大きさと位置を決める
        val pts = faces.flatMap { (f) -> listOf(f.tl, f.tr, f.bl, add(f.tr, sub(f.bl, f.tl))) }.map(::rotate)
        val minX = pts.minOf { it[0] }; val maxX = pts.maxOf { it[0] }
        val minY = pts.minOf { it[1] }; val maxY = pts.maxOf { it[1] }
        val k = (size - 2) / maxOf(maxX - minX, maxY - minY)
        val ox = (size - (maxX - minX) * k) / 2 - minX * k
        val oy = (size - (maxY - minY) * k) / 2 + maxY * k
        fun screen(p: DoubleArray): Pair<Int, Int> {
            val r = rotate(p)
            return (ox + r[0] * k).roundToInt() to (oy - r[1] * k).roundToInt()
        }

        val out = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF)
        for ((f, n) in faces) {
            // 手前を向いているほど明るく（インベントリの見た目に近づける）
            val light = (0.55 + 0.45 * n[2]).coerceIn(0.0, 1.0)
            val du = div(sub(f.tr, f.tl), f.tw.toDouble())
            val dv = div(sub(f.bl, f.tl), f.th.toDouble())
            for (j in 0 until f.th) for (i in 0 until f.tw) {
                val px = ((f.u + i) * scale).toInt().coerceIn(0, texture.width - 1)
                val py = ((f.v + j) * scale).toInt().coerceIn(0, texture.height - 1)
                val argb = texture.getRGB(px, py)
                if (argb ushr 24 < 128) continue
                g.color = shade(argb, light)
                val p0 = add(f.tl, add(mul(du, i.toDouble()), mul(dv, j.toDouble())))
                val corners = listOf(p0, add(p0, du), add(add(p0, du), dv), add(p0, dv)).map(::screen)
                g.fillPolygon(Polygon(corners.map { it.first }.toIntArray(), corners.map { it.second }.toIntArray(), 4))
            }
        }
        g.dispose()
        return out
    }

    /** 箱の 6 面。展開図: 上の段に上面・下面、下の段に左・正面・右・裏 */
    private fun faces(b: Box): List<Face> {
        val x0 = b.x; val x1 = b.x + b.w
        val y0 = b.y; val y1 = b.y + b.h
        val z0 = b.z; val z1 = b.z + b.d
        fun p(x: Double, y: Double, z: Double) = doubleArrayOf(x, y, z)
        return listOf(
            // 正面（手前）
            Face(b.u + b.d, b.v + b.d, b.w, b.h, p(x0, y1, z1), p(x1, y1, z1), p(x0, y0, z1), doubleArrayOf(0.0, 0.0, 1.0)),
            // 裏
            Face(b.u + 2 * b.d + b.w, b.v + b.d, b.w, b.h, p(x1, y1, z0), p(x0, y1, z0), p(x1, y0, z0), doubleArrayOf(0.0, 0.0, -1.0)),
            // 左
            Face(b.u, b.v + b.d, b.d, b.h, p(x0, y1, z0), p(x0, y1, z1), p(x0, y0, z0), doubleArrayOf(-1.0, 0.0, 0.0)),
            // 右
            Face(b.u + b.d + b.w, b.v + b.d, b.d, b.h, p(x1, y1, z1), p(x1, y1, z0), p(x1, y0, z1), doubleArrayOf(1.0, 0.0, 0.0)),
            // 上
            Face(b.u + b.d, b.v, b.w, b.d, p(x0, y1, z0), p(x1, y1, z0), p(x0, y1, z1), doubleArrayOf(0.0, 1.0, 0.0)),
            // 下
            Face(b.u + b.d + b.w, b.v, b.w, b.d, p(x0, y0, z1), p(x1, y0, z1), p(x0, y0, z0), doubleArrayOf(0.0, -1.0, 0.0)),
        )
    }

    private fun shade(argb: Int, light: Double): Color {
        fun ch(shift: Int) = ((argb shr shift and 0xFF) * light).roundToInt().coerceIn(0, 255)
        return Color(ch(16), ch(8), ch(0))
    }

    private fun add(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] + b[0], a[1] + b[1], a[2] + b[2])
    private fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    private fun mul(a: DoubleArray, s: Double) = doubleArrayOf(a[0] * s, a[1] * s, a[2] * s)
    private fun div(a: DoubleArray, s: Double) = doubleArrayOf(a[0] / s, a[1] / s, a[2] / s)
}
