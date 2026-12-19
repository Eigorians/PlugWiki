package com.eastcompany.eastsub.plugWiki.core

import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.node.Emphasis
import org.commonmark.node.Node
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text

/**
 * マイクラの書式記号（`§b` など。プラグインがアイテム名に付けたまま送ってくることが多い）。
 * 本文では色・太字などにし、GUI の名前やタイトルでは消す。保存されている文字はそのまま。
 *
 * - `§0`〜`§f` 色（白い背景で読めない明るい色は、少し濃くする。`§f` 白は普通の文字色）
 * - `§x§r§r§g§g§b§b` 16 進数の色
 * - `§l` 太字、`§o` 斜体、`§m` 取り消し線、`§r` 元に戻す。`§k` `§n` は消すだけ
 */
object McFormat {
    private val CODE = Regex("""§x(?:§[0-9a-fA-F]){6}|§[0-9a-fk-orA-FK-OR]""")

    /** 白い背景で読める色（マイクラの色に近いもの） */
    private val COLORS = mapOf(
        '0' to "#000000", '1' to "#0000aa", '2' to "#008a00", '3' to "#008b8b",
        '4' to "#aa0000", '5' to "#aa00aa", '6' to "#d48a00", '7' to "#777777",
        '8' to "#555555", '9' to "#3f3fe0", 'a' to "#2e9e2e", 'b' to "#1a9fbf",
        'c' to "#e03c3c", 'd' to "#c040c0", 'e' to "#b8a000",
    )

    fun strip(s: String): String = if ('§' !in s) s else CODE.replace(s, "")

    private data class Style(val color: String? = null, val bold: Boolean = false, val italic: Boolean = false, val strike: Boolean = false) {
        val plain: Boolean get() = color == null && !bold && !italic && !strike
    }

    /** 本文の文字の `§` を、色・太字などのノードにする（コードの中は Text ではないので触らない） */
    fun apply(root: Node) {
        val texts = ArrayList<Text>()
        fun collect(n: Node) {
            var c = n.firstChild
            while (c != null) {
                if (c is Text) { if ('§' in c.literal) texts += c } else collect(c)
                c = c.next
            }
        }
        collect(root)
        texts.forEach(::split)
    }

    private fun split(text: Text) {
        val lit = text.literal
        var style = Style()
        var last = 0
        val parts = ArrayList<Pair<String, Style>>()
        for (m in CODE.findAll(lit)) {
            if (m.range.first > last) parts += lit.substring(last, m.range.first) to style
            last = m.range.last + 1
            val code = m.value
            style = when {
                code.length > 2 -> Style(color = "#" + code.substring(2).replace("§", "").lowercase())
                else -> when (val c = code[1].lowercaseChar()) {
                    in COLORS -> Style(color = COLORS[c]) // 色を変えると、太字などは元に戻る（マイクラと同じ）
                    'f', 'r' -> Style()
                    'l' -> style.copy(bold = true)
                    'o' -> style.copy(italic = true)
                    'm' -> style.copy(strike = true)
                    else -> style // k（乱れる文字）・n（下線）は消すだけ
                }
            }
        }
        if (last < lit.length) parts += lit.substring(last) to style
        for ((s, st) in parts) {
            if (s.isEmpty()) continue
            var node: Node = Text(s)
            if (st.strike) node = Strikethrough("~~").apply { appendChild(node) }
            if (st.italic) node = Emphasis().apply { appendChild(node) }
            if (st.bold) node = StrongEmphasis().apply { appendChild(node) }
            if (st.color != null) node = ColorSpan(Colors.Style(st.color, null)).apply { appendChild(node) }
            text.insertBefore(node)
        }
        text.unlink()
    }
}
