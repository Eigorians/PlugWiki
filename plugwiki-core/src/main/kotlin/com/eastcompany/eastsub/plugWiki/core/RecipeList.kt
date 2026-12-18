package com.eastcompany.eastsub.plugWiki.core

/**
 * プラグインが足したレシピの一覧のページ（`recipes`）。Paper がサーバーのレシピを読んで [page] に渡す。
 * レシピは作業台の GUI（```` ```inventory 作業台 ````）で描く。
 */
object RecipeList {
    /** マスに置くアイテム。[item] は絵文字の名前（`diamond`、リソースパックなら `ns.path`） */
    data class Item(val item: String, val count: Int = 1, val label: String? = null)

    /**
     * 1 つのレシピ。[grid] は 3 × 3（形の無いレシピは、材料を左上から順に並べる）。
     * [plugin] はレシピの名前空間（多くはプラグイン名の小文字）
     */
    data class Recipe(val plugin: String, val key: String, val grid: List<List<Item?>>, val result: Item, val shapeless: Boolean = false)

    fun page(recipes: List<Recipe>): String = buildString {
        appendLine("# レシピ一覧")
        appendLine()
        appendLine("このページは、プラグインが足した作業台のレシピから PlugWiki が自動で作っています（サーバーを起動するたびに作り直すので、編集はできません）。バニラのレシピは載せていません。")
        if (recipes.isEmpty()) {
            appendLine()
            appendLine("プラグインが足したレシピはありません。")
            return@buildString
        }
        appendLine()
        appendLine("#contents")
        for ((plugin, list) in recipes.groupBy { it.plugin }.toSortedMap(String.CASE_INSENSITIVE_ORDER)) {
            appendLine()
            appendLine("## $plugin（${list.size}）")
            for (r in list.sortedBy { it.key }) {
                val name = r.result.label ?: r.result.item
                appendLine()
                appendLine("### ${heading(name)}")
                appendLine()
                appendLine("```inventory 作業台 「${title(name)}${if (r.shapeless) "（形は自由）" else ""}」")
                for (row in r.grid.take(3)) appendLine((0 until 3).joinToString(" | ") { row.getOrNull(it)?.let(::cell).orEmpty() })
                appendLine("-> " + cell(r.result))
                appendLine("```")
            }
        }
    }

    private fun cell(i: Item): String = buildString {
        append(i.item)
        if (i.count != 1) append("*").append(i.count)
        i.label?.let { append("「").append(title(it)).append("」") }
    }

    /** 「」と | はマスの書き方と重なるので取り除く */
    private fun title(s: String) = s.replace(Regex("[「」|\\n]"), " ").trim()

    private fun heading(s: String) = s.replace("\n", " ").trim()
}
