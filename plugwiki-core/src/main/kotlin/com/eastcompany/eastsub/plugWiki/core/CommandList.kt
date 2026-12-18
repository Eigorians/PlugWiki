package com.eastcompany.eastsub.plugWiki.core

/**
 * コマンド一覧のページ（`commands`）。
 *
 * 各プラグインは `commands/プラグイン名/コマンド` に、そのコマンド（`/shop` と `/shop ~` のサブコマンド全部）の説明ページを作る。
 * 長くなるなら、そのページの下（`commands/Shop/shop/sell` など）にさらに分け、元のページからリンクする。
 * PlugWiki は、コマンドの入口のページ（`commands/プラグイン名/コマンド`）だけを集めて、プラグインごとの表にする。
 * - コマンドの欄: ページのタイトル（そのページへのリンク）
 * - 説明の欄: タイトルのすぐ下の 1 段落目
 */
internal object CommandList {
    const val PAGE = "commands"
    const val PREFIX = "$PAGE/"
    private const val MAX_DESCRIPTION = 120

    data class Entry(val plugin: String, val path: String, val title: String, val description: String)

    /** コマンドの入口のページか（`commands/プラグイン名/コマンド`。その下に分けたページは一覧に出さない） */
    fun isCommandPage(path: String): Boolean = path.startsWith(PREFIX) && path.count { it == '/' } == 2

    fun entry(path: String, text: String): Entry = Entry(
        plugin = path.removePrefix(PREFIX).substringBefore('/'),
        path = path,
        title = MarkdownRenderer.extractTitle(text) ?: ("/" + path.substringAfterLast('/')),
        description = description(text),
    )

    /** タイトルのすぐ下の 1 段落目（見出し・表・リスト・コード・#contents などは飛ばす） */
    fun description(text: String): String {
        val lines = text.removePrefix("\uFEFF").lines()
        var i = lines.indexOfFirst { it.isNotBlank() }
        if (i < 0) return ""
        if (lines[i].trimStart().startsWith("# ")) i++
        val paragraph = ArrayList<String>()
        var inCode = false
        while (i < lines.size) {
            val t = lines[i].trim()
            i++
            if (t.startsWith("```")) { inCode = !inCode; if (paragraph.isNotEmpty()) break; continue }
            if (inCode) continue
            if (t.isEmpty()) { if (paragraph.isNotEmpty()) break; continue }
            val block = t.startsWith("#") || t.startsWith("|") || t.startsWith("<!--") || t.startsWith("- ") ||
                t.startsWith("* ") || t.matches(Regex("""\d+\.\s.*""")) || t.matches(Regex("""[-*_]{3,}"""))
            if (block) { if (paragraph.isNotEmpty()) break; continue }
            paragraph += t.removePrefix("> ")
        }
        // 日本語の行は、そのままつなぐ（英語の行の間だけ空白を入れる）
        val s = paragraph.reduceOrNull { acc, line ->
            if (acc.last().code < 0x80 && line.first().code < 0x80) "$acc $line" else acc + line
        }.orEmpty()
        return if (s.length > MAX_DESCRIPTION) s.take(MAX_DESCRIPTION).trimEnd() + "…" else s
    }

    /** 一覧ページの本文。[pageExists] はプラグイン名の見出しのリンク先（プラグインのページ）があるか */
    fun page(entries: List<Entry>, pageExists: (String) -> Boolean): String = buildString {
        appendLine("# コマンド一覧")
        appendLine()
        appendLine("このページは、各プラグインのコマンドのページ（`commands/プラグイン名/` の下）から PlugWiki が自動で作っています（編集はできません）。コマンドをクリックすると、詳しい説明のページが開きます。")
        if (entries.isEmpty()) {
            appendLine()
            appendLine("まだコマンドのページがありません。`commands/プラグイン名/コマンド名` というページを作ると、ここに載ります。")
            return@buildString
        }
        for ((plugin, list) in entries.groupBy { it.plugin }.toSortedMap(String.CASE_INSENSITIVE_ORDER)) {
            appendLine()
            val link = listOf(plugin, "$PREFIX$plugin").firstOrNull(pageExists)
            appendLine(if (link != null) "## [[$plugin>$link]]" else "## $plugin")
            appendLine()
            appendLine("| コマンド | 説明 |")
            appendLine("|:--|:--|")
            for (e in list.sortedBy { it.path.lowercase() }) {
                appendLine("| [${code(e.title)}](${PagePaths.urlPath(e.path)}) | ${cell(e.description)} |")
            }
        }
    }

    /** コマンドはコードとして出す（`<個数>` などがそのまま見える） */
    private fun code(s: String): String {
        val t = s.replace("|", "\\|")
        return if ('`' in t) "`` $t ``" else "`$t`"
    }

    private fun cell(s: String) = s.replace("|", "\\|")
}
