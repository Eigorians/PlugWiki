package com.eastcompany.eastsub.plugWiki.core

/**
 * 部品：プラグインが用意して最新に保つ、Web では編集できない本文のかたまり（表・インベントリの絵・画像など）。
 *
 * - プラグインは `<階層>/_parts/<部品名>` のページとして送る（`_` を含むので一覧に出ず、Web では編集できない）
 * - 人が書くページに `#part(部品名)` の行を書くと、そこに部品が入る（[expand]）
 * - 部品の中身は、Markdown として読む前に差し込む。だから部品の GUI のすぐ下に、ページ側で番号付きの説明を書ける
 */
object Parts {
    /** `#part(名前)` だけの行 */
    private val PART = Regex("""#part\((.+)\)""")

    /** 差し込んだ部品の前後に置く印（[MarkdownRenderer] が枠にする） */
    internal val BEGIN = Regex("""#partbegin\((.*)\)""")
    internal const val END = "#partend"
    internal const val MISSING_PREFIX = "!"

    data class Ref(val ref: String, val resolved: String?)

    /** 部品の先頭の `---` 〜 `---`（`summary: 概要`）。ページに差し込むときは出さない */
    private val FRONT = Regex("""\A\s*---[ \t]*\n(.*?)\n---[ \t]*(?:\n|\z)""", RegexOption.DOT_MATCHES_ALL)
    private val SUMMARY = Regex("""^\s*(?:summary|概要)\s*[:：]\s*(.*?)\s*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    /** 部品の概要（編集画面の「部品を入れる」に出す一言）。書いていなければ null */
    fun summary(text: String): String? =
        FRONT.find(text.removePrefix("\uFEFF").replace("\r\n", "\n"))?.groupValues?.get(1)
            ?.let { SUMMARY.find(it)?.groupValues?.get(1) }?.ifBlank { null }

    /** 先頭の `---` 〜 `---` を除いた本文 */
    fun body(text: String): String = text.removePrefix("\uFEFF").replace("\r\n", "\n").let { FRONT.replaceFirst(it, "") }

    /** 部品のページ名 → `#part(...)` に書く名前（`KeizaiPlugin/_parts/在庫` → `KeizaiPlugin/在庫`） */
    fun refOf(partPath: String): String {
        val dir = partPath.substringBeforeLast("/${PagePaths.PARTS_DIR}/", "")
        val name = partPath.substringAfterLast('/')
        return if (dir.isEmpty()) name else "$dir/$name"
    }

    /**
     * 本文の `#part(名前)` の行を、部品の中身に置き換える。コードブロックの中は置き換えない。
     * 部品の中の `#part` は置き換えない（入れ子にしない）。部品の先頭の `# 見出し` は除く。
     * @param read ページ名 → 本文（無ければ null）
     */
    fun expand(text: String, pagePath: String?, read: (String) -> String?): String = expandWithLines(text, pagePath, read).first

    /**
     * [expand] と同じ。あわせて、できた本文の各行が、元の本文の何行目から来たかを返す（部品の中身は `#part` の行）。
     * 編集画面のプレビューで、カーソルのある行を探すのに使う
     */
    fun expandWithLines(text: String, pagePath: String?, read: (String) -> String?): Pair<String, IntArray> {
        val lines = text.lines()
        if (!text.contains("#part(")) return text to IntArray(lines.size) { it }
        var inFence = false
        val origin = ArrayList<Int>()
        val out = lines.mapIndexed { i, line ->
            val t = line.trim()
            if (t.startsWith("```") || t.startsWith("~~~")) inFence = !inFence
            val m = if (inFence) null else PART.matchEntire(t)
            val r = if (m == null) line else partText(m.groupValues[1].trim(), pagePath, read)
            repeat(r.count { it == '\n' } + 1) { origin += i }
            r
        }.joinToString("\n")
        return out to origin.toIntArray()
    }

    private fun partText(ref: String, pagePath: String?, read: (String) -> String?): String {
        val found = PagePaths.partCandidates(pagePath, ref).firstNotNullOfOrNull { p -> read(p)?.let { p to it } }
        return if (found == null) {
            "\n#partbegin(${encode(MISSING_PREFIX + ref)})\n\n（部品「$ref」はまだありません。プラグインが送ると、ここに出ます）\n\n$END\n"
        } else {
            val body = body(found.second).lines()
                .dropWhile { it.isBlank() }
                .let { if (it.firstOrNull()?.startsWith("# ") == true) it.drop(1) else it }
                .joinToString("\n").trim()
            "\n#partbegin(${encode(found.first)})\n\n$body\n\n$END\n"
        }
    }

    /** 印の中のページ名は、Markdown の記号（`_` `*` など）に化けないよう、英数字と % だけにする */
    internal fun encode(s: String): String =
        java.net.URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20").replace("_", "%5F").replace("*", "%2A").replace("-", "%2D").replace(".", "%2E")

    internal fun decode(s: String): String = java.net.URLDecoder.decode(s.replace("+", "%2B"), Charsets.UTF_8)

    /** 本文で使っている部品（`#part` の行）。[resolve] で実際のページ名にする */
    fun references(text: String, pagePath: String?, exists: (String) -> Boolean): List<Ref> {
        if (!text.contains("#part(")) return emptyList()
        var inFence = false
        return text.lines().mapNotNull { line ->
            val t = line.trim()
            if (t.startsWith("```") || t.startsWith("~~~")) inFence = !inFence
            val m = if (inFence) null else PART.matchEntire(t)
            m?.groupValues?.get(1)?.trim()?.let { ref -> Ref(ref, PagePaths.partCandidates(pagePath, ref).firstOrNull(exists)) }
        }
    }
}
