package com.eastcompany.eastsub.plugWiki.core

import org.commonmark.node.AbstractVisitor
import org.commonmark.node.CustomBlock
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.renderer.NodeRenderer
import org.commonmark.renderer.html.HtmlNodeRendererContext

/**
 * マインクラフトのインベントリ風の表示。
 *
 * ````
 * ```inventory チェスト 3段 「ショップ」
 * black_stained_glass_pane | diamond_sword#1「伝説の剣」 | | emerald*12#2
 * ```
 *
 * 1. 伝説の剣の説明（長文でよい）
 * 2. エメラルドの説明
 * ````
 *
 * - 1 行が 1 段、`|` で区切ったものが 1 マス（空のマスは空のまま）
 * - マスは `アイテム*個数#番号「表示名」`。個数・番号・表示名は省ける。アイテムは絵文字の名前（`:` は付けても付けなくてもよい）
 * - 番号はマスの左上に出る。GUI のすぐ下の番号付きリストが、その番号の説明になる（同じ番号を複数のマスに付けてよい）
 * - 番号のマスは、番号ごとの色の枠で囲む。並んだ同じ番号は 1 つの枠にまとめ、同じ番号にはさまれた空のマスも枠に入れる（[frames]）
 * - 画面の種類ごとの並び:
 *   - チェスト: 9 マス × 1〜6 段 / ホッパー: 5 マス × 1 段 / ディスペンサー・ドロッパー: 3 × 3
 *   - 作業台: 3 × 3 と `-> 完成品`
 *   - 醸造台: `燃料: …` `材料: …` `瓶: … | … | …`（ラベルを省くなら 1 行目が 燃料 | 材料、2 行目が瓶 3 つ）
 *   - 金床: `名前: 入れる文字` と、材料 2 つの行（`… | …`）と `-> 完成品`。`コスト: 5` で経験値コスト。名前の欄にも `#番号` を付けられる
 * - マスの後ろに `-> 画面` と書くと、押したときに開く画面になる。同じページにそのタイトルの GUI があればそこへ、無ければそのページへ移る
 */
internal class InventoryGui(
    val kind: Kind,
    val title: String,
    /** マスの並び（醸造台は [燃料, 材料] と [瓶, 瓶, 瓶]、金床は [材料, 材料]） */
    val rows: List<List<Slot?>>,
    /** 作業台・金床の完成品 */
    val result: Slot? = null,
    /** 金床の名前の欄 */
    val text: String? = null,
    /** 金床の名前の欄の番号 */
    val textNumber: String? = null,
    /** 金床の経験値コスト */
    val cost: String? = null,
) {
    enum class Kind(val defaultTitle: String, val words: Set<String>) {
        CHEST("チェスト", setOf("チェスト", "chest", "ラージチェスト", "large_chest")),
        CRAFTING("作業台", setOf("作業台", "crafting", "crafting_table", "workbench", "レシピ")),
        HOPPER("ホッパー", setOf("ホッパー", "hopper")),
        DISPENSER("ディスペンサー", setOf("ディスペンサー", "dispenser")),
        DROPPER("ドロッパー", setOf("ドロッパー", "dropper")),
        BREWING("醸造台", setOf("醸造台", "brewing", "brewing_stand")),
        ANVIL("金床", setOf("金床", "anvil")),
    }

    /** マスを囲む枠。となりも同じ番号なら、その側の線は引かない。[badge] は番号を出すマス（枠ごとに左上の 1 つ） */
    class Frame(val number: String, val top: Boolean, val right: Boolean, val bottom: Boolean, val left: Boolean, val badge: Boolean)

    /** [goto] は押したときに開く画面（GUI のタイトルかページ名） */
    data class Slot(val item: String, val count: String?, val number: String?, val label: String?, val goto: String? = null)

    companion object {
        private val ROWS = Regex("""(\d+)\s*段|rows\s*=\s*(\d+)""")
        private val TITLE = Regex("""「(.*?)」|"(.*?)"""")
        private val ITEM = Regex("""^:?([a-z0-9_\-]+(?:\.[a-z0-9_\-]+)*):?""")
        private val COUNT = Regex("""\*\s*(\d{1,4})""")
        private val NUMBER = Regex("""#\s*(\d{1,3})""")
        private val RESULT = Regex("""^\s*(?:->|→|=>)\s*(.*)$""")
        /** マスの後ろの `-> 開く画面` */
        private val GOTO = Regex("""\s*(?:->|→|=>)\s*(.*)$""")
        /** 名前の欄の後ろの `#番号` */
        private val TAIL_NUMBER = Regex("""\s*#\s*(\d{1,3})\s*$""")
        /** `名前: …` のようなラベル付きの行 */
        private val LABELED = Regex("""^\s*(名前|name|テキスト|text|コスト|cost|燃料|fuel|材料|ingredient|瓶|bottles?)\s*[:：]\s*(.*)$""", RegexOption.IGNORE_CASE)

        /** ```` ```inventory ```` のブロックか */
        fun isInventory(info: String?): Boolean = info?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.lowercase() == "inventory"

        fun parse(info0: String, body0: String): InventoryGui {
            // プラグインがアイテム名に付けたマイクラの書式記号（§b など）は消す
            val info = McFormat.strip(info0)
            val body = McFormat.strip(body0)
            val rest = info.trim().removeRange(0, "inventory".length)
            val title = TITLE.find(rest)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
            val words = TITLE.replace(rest, " ").trim().split(Regex("\\s+")).map { it.lowercase() }
            val kind = Kind.entries.firstOrNull { k -> words.any { it in k.words } } ?: Kind.CHEST
            val all = body.lines().map { it.trimEnd() }.dropLastWhile { it.isBlank() }.dropWhile { it.isBlank() }
            // ラベル付きの行と、完成品の行を取り出す
            val labels = HashMap<String, String>()
            val lines = all.filter { line ->
                val m = LABELED.matchEntire(line) ?: return@filter true
                labels[key(m.groupValues[1])] = m.groupValues[2].trim()
                false
            }
            val result = lines.firstNotNullOfOrNull { RESULT.matchEntire(it)?.groupValues?.get(1) }?.let(::cell)
            val grid = lines.filter { RESULT.matchEntire(it) == null }
            fun rows(n: Int, width: Int) = grid.take(n).map { row(it, width) }.let { it + List(n - it.size) { List(width) { null } } }
            val t = title ?: kind.defaultTitle

            return when (kind) {
                Kind.CHEST -> {
                    val large = words.any { it == "ラージチェスト" || it == "large_chest" }
                    val asked = ROWS.find(rest)?.let { (it.groupValues[1].ifEmpty { it.groupValues[2] }).toIntOrNull() }
                    InventoryGui(kind, t, rows((asked ?: if (large) 6 else grid.size).coerceIn(1, 6), 9))
                }
                Kind.HOPPER -> InventoryGui(kind, t, rows(1, 5))
                Kind.DISPENSER, Kind.DROPPER -> InventoryGui(kind, t, rows(3, 3))
                Kind.CRAFTING -> InventoryGui(kind, t, rows(3, 3), result)
                Kind.BREWING -> {
                    val top = grid.getOrNull(0)?.let { row(it, 2) } ?: List(2) { null }
                    val fuel = labels["fuel"]?.let(::cell) ?: top[0]
                    val ingredient = labels["ingredient"]?.let(::cell) ?: top[1]
                    val bottles = labels["bottles"]?.let { row(it, 3) } ?: grid.getOrNull(1)?.let { row(it, 3) } ?: List(3) { null }
                    InventoryGui(kind, t, listOf(listOf(fuel, ingredient), bottles))
                }
                Kind.ANVIL -> {
                    val raw = labels["text"]
                    val n = raw?.let { TAIL_NUMBER.find(it) }
                    InventoryGui(
                        kind, t, rows(1, 2), result,
                        text = (if (n != null) raw.removeRange(n.range) else raw)?.trim()?.removeSurrounding("「", "」")?.removeSurrounding("\""),
                        textNumber = n?.groupValues?.get(1),
                        cost = labels["cost"]?.ifEmpty { null },
                    )
                }
            }
        }

        /**
         * マスの並びの番号から、枠を決める。
         * 同じ段（次に同じ列）で同じ番号にはさまれた空のマスは、その番号の枠に入れる。縦横につながった同じ番号が 1 つの枠になる
         */
        fun frames(rows: List<List<Slot?>>): List<List<Frame?>> {
            val numbers = rows.map { row -> row.map { it?.number }.toTypedArray() }
            /** [cells]（1 段か 1 列）の、同じ番号にはさまれた空のマスを埋める */
            fun fill(cells: List<Pair<Int, Int>>) {
                var from = -1
                for ((i, c) in cells.withIndex()) {
                    val n = numbers[c.first][c.second]
                    if (n != null) {
                        if (from >= 0 && cells[from].let { numbers[it.first][it.second] } == n) {
                            for (k in from + 1 until i) numbers[cells[k].first][cells[k].second] = n
                        }
                        from = i
                    } else if (rows[c.first][c.second] != null) {
                        from = -1 // 番号の無いアイテムをまたいでは、つなげない
                    }
                }
            }
            val width = rows.maxOfOrNull { it.size } ?: 0
            rows.forEachIndexed { y, row -> fill(row.indices.map { y to it }) }
            for (x in 0 until width) fill(rows.indices.filter { x < rows[it].size }.map { it to x })

            fun at(y: Int, x: Int) = numbers.getOrNull(y)?.getOrNull(x)
            val seen = HashSet<Pair<Int, Int>>()
            return rows.mapIndexed { y, row ->
                row.indices.map { x ->
                    val n = at(y, x) ?: return@map null
                    // 左上から順に見るので、まだ見ていない枠の最初のマスに番号を出す
                    val first = (y to x) !in seen
                    if (first) {
                        val queue = ArrayDeque(listOf(y to x))
                        while (queue.isNotEmpty()) {
                            val c = queue.removeFirst()
                            if (at(c.first, c.second) != n || !seen.add(c)) continue
                            queue += listOf(c.first - 1 to c.second, c.first + 1 to c.second, c.first to c.second - 1, c.first to c.second + 1)
                        }
                    }
                    Frame(n, at(y - 1, x) != n, at(y, x + 1) != n, at(y + 1, x) != n, at(y, x - 1) != n, first)
                }
            }
        }

        private fun key(label: String): String = when (label.lowercase()) {
            "名前", "name", "テキスト", "text" -> "text"
            "コスト", "cost" -> "cost"
            "燃料", "fuel" -> "fuel"
            "材料", "ingredient" -> "ingredient"
            else -> "bottles"
        }

        private fun row(line: String, width: Int): List<Slot?> {
            val cells = line.split('|').map(::cell)
            return List(width) { cells.getOrNull(it) }
        }

        private fun cell(text: String): Slot? {
            val go = GOTO.find(text)
            val goto = go?.groupValues?.get(1)?.trim()?.removeSurrounding("「", "」")?.removeSurrounding("[[", "]]")?.ifEmpty { null }
            val t = (if (go != null) text.removeRange(go.range) else text).trim()
            if (t.isEmpty()) return null
            val label = TITLE.find(t)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
            val rest = TITLE.replace(t, "").trim()
            val item = ITEM.find(rest.lowercase())?.groupValues?.get(1) ?: return null
            return Slot(
                item,
                COUNT.find(rest)?.groupValues?.get(1),
                NUMBER.find(rest)?.groupValues?.get(1),
                label?.trim()?.ifEmpty { null },
                goto,
            )
        }

        /**
         * ```` ```inventory ```` のブロックを [InventoryBlock] にする。すぐ後ろの番号付きリストは、その説明として中に入れる
         */
        fun transform(doc: Node) {
            val blocks = ArrayList<FencedCodeBlock>()
            doc.accept(object : AbstractVisitor() {
                override fun visit(fencedCodeBlock: FencedCodeBlock) {
                    if (isInventory(fencedCodeBlock.info)) blocks += fencedCodeBlock
                }
            })
            val guis = blocks.map { parse(it.info, it.literal) }
            // 開く画面は、同じページの GUI のタイトルで探す（同じタイトルなら先のもの）
            val ids = HashMap<String, String>()
            guis.forEachIndexed { i, g -> ids.putIfAbsent(g.title, "inv${i + 1}") }
            blocks.forEachIndexed { i, code ->
                val block = InventoryBlock(guis[i], "inv${i + 1}", ids)
                block.sourceSpans = code.sourceSpans
                code.insertBefore(block)
                val next = code.next
                val part = block.parent as? PartBlock
                code.unlink()
                if (next is OrderedList) {
                    next.unlink()
                    block.appendChild(next)
                } else if (next == null && part != null && part.next is OrderedList) {
                    // 部品の最後が GUI なら、部品のすぐ後ろ（ページ側。人が直せる）の番号付きリストを説明にする。
                    // リストは部品の枠の外に置いたまま、番号だけを GUI と結び付ける
                    val list = part.next as OrderedList
                    val desc = InventoryDesc(block)
                    list.insertBefore(desc)
                    list.unlink()
                    desc.appendChild(list)
                }
            }
        }
    }
}

/** 本文の中のインベントリ。[id] はページの中で一意（番号のリンク先に使う） */
internal class InventoryBlock(
    val gui: InventoryGui,
    val id: String,
    /** 同じページの GUI のタイトル → id（開く画面のリンク先） */
    val titles: Map<String, String> = emptyMap(),
) : CustomBlock() {
    /** 同じページの見出しの文字（絵文字を除く）→ id（`-> #見出し` のリンク先）。描く前に MarkdownRenderer が入れる */
    var headings: Map<String, String> = emptyMap()

    /** 元の本文の何行目か（編集画面のプレビューだけ。data-line） */
    var sourceLine: Int? = null
}

/** GUI から離れた場所（部品の枠の外）にある、その GUI の番号の説明（中に番号付きリストが 1 つ） */
internal class InventoryDesc(val block: InventoryBlock) : CustomBlock()

internal class InventoryDescRenderer(private val context: HtmlNodeRendererContext) : NodeRenderer {
    override fun getNodeTypes(): Set<Class<out Node>> = setOf(InventoryDesc::class.java)

    override fun render(node: Node) {
        var child = node.firstChild
        while (child != null) {
            val next = child.next
            context.render(child)
            child = next
        }
    }
}

internal class InventoryRenderer(
    private val context: HtmlNodeRendererContext,
    private val emojiExists: (String) -> Boolean,
) : NodeRenderer {
    private val out = context.writer

    override fun getNodeTypes(): Set<Class<out Node>> = setOf(InventoryBlock::class.java)

    override fun render(node: Node) {
        val block = node as InventoryBlock
        val gui = block.gui
        out.line()
        val line = block.sourceLine?.let { " data-line=\"$it\"" }.orEmpty()
        out.raw("""<div class="inv" id="${block.id}"$line><div class="inv-title">${esc(gui.title)}</div>""")
        when (gui.kind) {
            InventoryGui.Kind.CHEST -> grid(block, gui.rows, 9)
            InventoryGui.Kind.HOPPER -> grid(block, gui.rows, 5)
            InventoryGui.Kind.DISPENSER, InventoryGui.Kind.DROPPER -> grid(block, gui.rows, 3, "inv-center")
            InventoryGui.Kind.CRAFTING -> {
                out.raw("""<div class="inv-craft">""")
                grid(block, gui.rows, 3)
                out.raw("""<div class="inv-arrow">➜</div>""")
                slot(block, gui.result, big = true)
                out.raw("</div>")
            }
            InventoryGui.Kind.BREWING -> {
                // ゲームと同じ配置: 左上に燃料、上の真ん中に材料、下に瓶 3 つ
                val (fuel, ingredient) = gui.rows[0]
                out.raw("""<div class="inv-brew">""")
                slot(block, fuel, extra = "b-fuel")
                out.raw("""<div class="b-fuelbar"></div><div class="b-bubbles">°∘°</div>""")
                slot(block, ingredient, extra = "b-ing")
                out.raw("""<div class="b-arrow">↓</div><div class="b-pipe"></div>""")
                gui.rows[1].forEachIndexed { i, b -> slot(block, b, extra = "b-bottle b-bottle${i + 1}") }
                out.raw("</div>")
            }
            InventoryGui.Kind.ANVIL -> {
                val n = gui.textNumber
                out.raw("""<div class="inv-anvil"><div class="inv-name"${n?.let { """ data-n="$it"""" }.orEmpty()}>""")
                out.raw("""<span class="inv-text">${esc(gui.text.orEmpty())}</span>""")
                if (n != null) out.raw("""<a class="inv-badge" href="#${block.id}-$n">$n</a>""")
                out.raw("""</div><div class="inv-craft">""")
                slot(block, gui.rows[0][0])
                out.raw("""<div class="inv-plus">+</div>""")
                slot(block, gui.rows[0][1])
                out.raw("""<div class="inv-arrow">➜</div>""")
                slot(block, gui.result)
                out.raw("</div>")
                gui.cost?.let { out.raw("""<div class="inv-cost">経験値コスト: ${esc(it)}</div>""") }
                out.raw("</div>")
            }
        }
        out.raw("</div>")
        out.line()
        // 説明（番号付きリスト）
        var child = block.firstChild
        while (child != null) {
            val next = child.next
            context.render(child)
            child = next
        }
    }

    private fun grid(block: InventoryBlock, rows: List<List<InventoryGui.Slot?>>, cols: Int, extra: String = "") {
        out.raw("""<div class="inv-grid $extra" style="--cols:$cols">""")
        val frames = InventoryGui.frames(rows)
        rows.forEachIndexed { y, row -> row.forEachIndexed { x, s -> slot(block, s, frame = frames[y][x]) } }
        out.raw("</div>")
    }

    /**
     * マスに出す絵文字。custom_model_data の文字まで付けた名前（`minecraft.name_tag.app_chat`）の絵が無ければ、
     * 文字を外したアイテムの絵（`minecraft.name_tag` → ゲームの `name_tag`）にする
     */
    private fun iconName(item: String): String? {
        if (emojiExists(item)) return item
        if (item.count { it == '.' } < 2) return null
        val base = item.substringBeforeLast('.')
        return when {
            emojiExists(base) -> base
            base.startsWith("minecraft.") && emojiExists(base.removePrefix("minecraft.")) -> base.removePrefix("minecraft.")
            else -> null
        }
    }

    /** 枠の線と、（枠の左上のマスなら）番号 */
    private fun frame(block: InventoryBlock, f: InventoryGui.Frame) {
        val sides = listOfNotNull("t".takeIf { f.top }, "r".takeIf { f.right }, "b".takeIf { f.bottom }, "l".takeIf { f.left })
        out.raw("""<i class="${(listOf("inv-frame") + sides).joinToString(" ")}"></i>""")
        if (f.badge) out.raw("""<a class="inv-badge" href="#${block.id}-${f.number}">${f.number}</a>""")
    }

    private fun slot(
        block: InventoryBlock,
        s: InventoryGui.Slot?,
        big: Boolean = false,
        extra: String = "",
        frame: InventoryGui.Frame? = s?.number?.let { InventoryGui.Frame(it, top = true, right = true, bottom = true, left = true, badge = true) },
    ) {
        val cls = listOf("inv-slot", if (big) "big" else "", extra).filter { it.isNotEmpty() }.joinToString(" ")
        if (s == null) {
            out.raw("""<div class="$cls"${frame?.let { """ data-n="${it.number}"""" }.orEmpty()}>""")
            if (frame != null) frame(block, frame)
            out.raw("</div>")
            return
        }
        val name = s.label ?: s.item
        val n = s.number?.let { """ data-n="$it"""" }.orEmpty()
        // 開く画面: 同じページの GUI ならそこへ、無ければそのページへ
        val href = s.goto?.let { g ->
            if (g.startsWith("#")) block.headings[g.removePrefix("#").trim()]?.let { "#$it" } // 同じページの見出し
            else block.titles[g]?.let { "#$it" } ?: PagePaths.normalize(g)?.let(PagePaths::urlPath)
        }
        val go = if (href != null) """ data-go="${esc(href)}" data-go-name="${esc(s.goto)}"""" else ""
        out.raw("""<div class="$cls${if (href != null) " go" else ""}"$n data-name="${esc(name)}"$go>""")
        val icon = iconName(s.item)
        if (icon != null) {
            out.raw("""<img src="${emojiUrl(icon)}" alt=":${s.item}:" loading="lazy">""")
        } else {
            // 絵文字が無いアイテムは、名前の頭の文字だけ出す
            out.raw("""<span class="inv-missing">${esc(s.item.substringAfterLast('.').take(3))}</span>""")
        }
        if (s.count != null && s.count != "1") out.raw("""<span class="inv-count">${s.count}</span>""")
        if (frame != null) frame(block, frame)
        if (href != null) out.raw("""<a class="inv-go" href="${esc(href)}" title="${esc(s.goto!!)}">➜</a>""")
        out.raw("</div>")
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
