package com.eastcompany.eastsub.plugWiki.core

import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.node.CustomNode
import org.commonmark.node.Node
import org.commonmark.node.Text
import org.commonmark.renderer.NodeRenderer
import org.commonmark.renderer.html.HtmlNodeRendererContext
import java.util.IdentityHashMap

/**
 * 色（atwiki と同じ書き方）。
 * - `&color(red){文字}` 文字の色、`&color(red,#fff3c4){文字}` 背景色も。`&color(,yellow){文字}` は背景色だけ
 * - 表のマスの先頭に `BGCOLOR(#ffe0e0):` でマスの背景色、`COLOR(red):` でマスの文字の色（両方書ける）
 *
 * - `&size(20){文字}` 文字の大きさ（px。8〜64。それ以外の数は大きさを変えない）
 *
 * 色は英語の色の名前（red など）か `#` と 16 進数（#f00・#ff0000）だけ。それ以外は色にしない。
 */
object Colors {
    private val START = Regex("""&(color|size)\(([^(){}]*)\)\{""")
    private val CELL = Regex("""^\s*(BGCOLOR|COLOR)\(([^()]*)\):""", RegexOption.IGNORE_CASE)
    private val VALID = Regex("""#[0-9a-fA-F]{3}(?:[0-9a-fA-F]{3})?|[a-zA-Z]{1,20}""")

    fun valid(c: String): String? = c.trim().takeIf { VALID.matches(it) }

    fun validSize(s: String): Int? = s.trim().toIntOrNull()?.takeIf { it in 8..64 }

    data class Style(val color: String?, val background: String?, val size: Int? = null) {
        val css: String get() = listOfNotNull(
            color?.let { "color:$it" },
            background?.let { "background-color:$it" },
            size?.let { "font-size:${it}px" },
        ).joinToString(";")
    }

    /** `&color(..){..}` を [ColorSpan] にし、表のマスの色を返す（マス → 色） */
    fun apply(doc: Node): IdentityHashMap<Node, Style> {
        val cells = IdentityHashMap<Node, Style>()
        walk(doc, cells)
        return cells
    }

    private fun walk(parent: Node, cells: IdentityHashMap<Node, Style>) {
        if (parent is TableCell) cellStyle(parent)?.let { cells[parent] = it }
        var node = parent.firstChild
        while (node != null) {
            node = if (node is Text) spans(node) else {
                walk(node, cells)
                node.next
            }
        }
    }

    private fun cellStyle(cell: TableCell): Style? {
        val text = cell.firstChild as? Text ?: return null
        var lit = text.literal
        var color: String? = null
        var bg: String? = null
        var found = false
        while (true) {
            val m = CELL.find(lit) ?: break
            val c = valid(m.groupValues[2])
            if (m.groupValues[1].equals("BGCOLOR", true)) bg = c else color = c
            lit = lit.substring(m.range.last + 1)
            found = true
        }
        if (!found) return null
        lit = lit.trimStart()
        if (lit.isEmpty()) text.unlink() else text.literal = lit
        return Style(color, bg).takeIf { it.color != null || it.background != null }
    }

    /** [text] の中の `&color(..){` から、対応する `}` までを [ColorSpan] にする。次に見る兄弟を返す */
    private fun spans(text: Text): Node? {
        val lit = text.literal
        val m = START.find(lit) ?: return text.next
        // 閉じる `}` が同じ親の中に無ければ、ただの文字
        val after = lit.substring(m.range.last + 1)
        if ('}' !in after) {
            var n = text.next
            var closed = false
            while (n != null) {
                if (n is Text && '}' in n.literal) { closed = true; break }
                n = n.next
            }
            if (!closed) return text.next
        }
        val args = m.groupValues[2].split(',')
        val style = if (m.groupValues[1] == "size") Style(null, null, validSize(args[0]))
        else Style(args.getOrNull(0)?.let(::valid), args.getOrNull(1)?.let(::valid))
        val span = ColorSpan(style)
        val before = lit.substring(0, m.range.first)
        text.insertAfter(span)
        if (before.isEmpty()) text.unlink() else text.literal = before

        if ('}' in after) {
            val i = after.indexOf('}')
            if (i > 0) span.appendChild(Text(after.substring(0, i)))
            val rest = after.substring(i + 1)
            if (rest.isNotEmpty()) {
                val r = Text(rest)
                span.insertAfter(r)
                return r
            }
            return span.next
        }
        if (after.isNotEmpty()) span.appendChild(Text(after))
        var n = span.next
        while (n != null) {
            val next = n.next
            if (n is Text && '}' in n.literal) {
                val i = n.literal.indexOf('}')
                if (i > 0) span.appendChild(Text(n.literal.substring(0, i)))
                val rest = n.literal.substring(i + 1)
                if (rest.isEmpty()) {
                    n.unlink()
                    return next
                }
                n.literal = rest
                return n
            }
            span.appendChild(n)
            n = next
        }
        return null
    }
}

/** `&color(..){..}` の中身 */
class ColorSpan(val style: Colors.Style) : CustomNode()

internal class ColorSpanRenderer(private val context: HtmlNodeRendererContext) : NodeRenderer {
    private val html = context.writer

    override fun getNodeTypes(): Set<Class<out Node>> = setOf(ColorSpan::class.java)

    override fun render(node: Node) {
        val css = (node as ColorSpan).style.css
        if (css.isNotEmpty()) html.tag("span", mapOf("style" to css))
        var child = node.firstChild
        while (child != null) {
            val next = child.next
            context.render(child)
            child = next
        }
        if (css.isNotEmpty()) html.tag("/span")
    }
}
