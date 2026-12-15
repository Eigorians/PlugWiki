package com.eastcompany.eastsub.plugWiki.core

import java.awt.Color
import java.awt.Polygon
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.math.roundToInt

/**
 * チェストの絵文字を、チェストの画像（textures/entity/chest にある 64×64 の画像）から
 * インベントリと同じ斜め上からの立体の絵として描く。
 *
 * チェストの画像は、本体・ふた・留め金の箱の展開図になっている。ゲームではモデルを上下に裏返して使うので、
 * 展開図の「下の面」が上面、「4 番目の側面」が正面（留め金のある面）になり、側面の絵は上下が逆さまに入っている。
 */
internal object ChestIcon {
    /** 出来上がる絵の大きさ（ピクセル） */
    const val SIZE = 64

    /** 1 マス（テクスチャの 1 ピクセル）を何ピクセルで描くか。普通のブロック（16 マス）がちょうど収まる大きさ */
    private const val K = SIZE / 32.0
    private const val COS = 0.8660254
    private const val SIN = 0.5

    /** 面の明るさ（ゲームのインベントリの見た目に合わせる） */
    private const val TOP = 1.0
    private const val FRONT = 0.8
    private const val SIDE = 0.6

    /** 展開図の中の箱。(u, v) は左上、w は幅、h は高さ、d は奥行き */
    private class Box(val u: Int, val v: Int, val w: Int, val h: Int, val d: Int)

    private val LID = Box(0, 0, 14, 5, 14)
    private val BASE = Box(0, 19, 14, 10, 14)
    private val LATCH = Box(0, 0, 2, 4, 1)

    fun render(texture: BufferedImage): BufferedImage {
        // 64×64 でない画像（リソースパック由来など）は、64×64 として扱えるよう倍率を掛ける
        val scale = texture.width / 64.0
        val out = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF)

        // 置き場所（x: 右へ、y: 上へ、z: 奥へ。チェストの左手前の下の角が 0）。普通のブロックの 16 マスの中に置く
        fun draw(box: Box, x: Double, y: Double, z: Double) {
            drawBox(g, texture, scale, box, x, y, z)
        }
        draw(BASE, 1.0, 0.0, 1.0)
        draw(LID, 1.0, 9.0, 1.0)
        draw(LATCH, 7.0, 7.0, 0.0)
        g.dispose()
        return out
    }

    /** 3 次元の点を絵の上の点にする。正面（z が手前）が左下、右の側面が右下に見える向き */
    private fun project(x: Double, y: Double, z: Double): Pair<Double, Double> {
        // 普通のブロック（16×16×16）が絵の真ん中に来るように位置を合わせる
        val sx = (x + z) * COS * K
        val sy = (x * SIN - z * SIN - y) * K
        val ox = (SIZE - 32 * COS * K) / 2
        val oy = (SIZE - (32 * SIN + 16) * K) / 2 + (16 * SIN + 16) * K
        return (ox + sx) to (oy + sy)
    }

    private fun drawBox(g: java.awt.Graphics2D, tex: BufferedImage, scale: Double, b: Box, x: Double, y: Double, z: Double) {
        // 正面（手前、z = z）: 4 番目の側面。絵は上下が逆さま
        face(g, tex, scale, b.u + 2 * b.d + b.w, b.v + b.d, b.w, b.h, FRONT, flipV = true) { i, j ->
            project(x + i, y + b.h - j, z)
        }
        // 右の側面（x = x + w）: 1 番目の側面。手前から奥へ
        face(g, tex, scale, b.u, b.v + b.d, b.d, b.h, SIDE, flipV = true) { i, j ->
            project(x + b.w, y + b.h - j, z + i)
        }
        // 上面: 展開図の「下の面」
        face(g, tex, scale, b.u + b.d + b.w, b.v, b.w, b.d, TOP, flipV = false) { i, j ->
            project(x + i, y + b.h, z + j)
        }
    }

    /**
     * 展開図の (u, v) から w×h の面を、1 マスずつ平行四辺形にして塗る。
     * corner(i, j) はマスの角 (i, j) を絵の上の点にする関数（i: 横、j: 縦。どちらも 0 〜 w / h）
     */
    private fun face(
        g: java.awt.Graphics2D, tex: BufferedImage, scale: Double,
        u: Int, v: Int, w: Int, h: Int, light: Double, flipV: Boolean,
        corner: (Double, Double) -> Pair<Double, Double>,
    ) {
        for (j in 0 until h) for (i in 0 until w) {
            val ty = if (flipV) v + h - 1 - j else v + j
            val px = ((u + i) * scale).toInt().coerceIn(0, tex.width - 1)
            val py = (ty * scale).toInt().coerceIn(0, tex.height - 1)
            val argb = tex.getRGB(px, py)
            if (argb ushr 24 < 128) continue
            g.color = shade(argb, light)
            val pts = listOf(corner(i.toDouble(), j.toDouble()), corner(i + 1.0, j.toDouble()), corner(i + 1.0, j + 1.0), corner(i.toDouble(), j + 1.0))
            g.fillPolygon(Polygon(pts.map { it.first.roundToInt() }.toIntArray(), pts.map { it.second.roundToInt() }.toIntArray(), 4))
        }
    }

    private fun shade(argb: Int, light: Double): Color {
        fun ch(shift: Int) = ((argb shr shift and 0xFF) * light).roundToInt().coerceIn(0, 255)
        return Color(ch(16), ch(8), ch(0))
    }
}
