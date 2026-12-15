package com.eastcompany.eastsub.plugWiki.core

import java.nio.file.Path

data class WikiConfig(
    val pagesDir: Path,
    val apiKey: String,
    val host: String = "0.0.0.0",
    val port: Int = 8080,
    val title: String = "PlugWiki",
    /** 外部から見た URL（例: https://wiki.example.com）。空なら http://localhost:port */
    val publicUrl: String = "",
    /** Markdown 中の生 HTML を許可するか */
    val allowHtml: Boolean = false,
    /** 右メニューの「最近更新されたページ」の件数 */
    val recentCount: Int = 10,
    /** atwiki の記事メニューを取り込む元の URL（例: https://w.atwiki.jp/xxx/pages/2.html）。空なら取り込まない */
    val atwikiMenuUrl: String = "",
    /** 取り込む間隔（分） */
    val atwikiMenuIntervalMinutes: Long = 5,
) {
    val baseUrl: String
        get() = publicUrl.ifBlank { "http://localhost:$port" }.trimEnd('/')
}
