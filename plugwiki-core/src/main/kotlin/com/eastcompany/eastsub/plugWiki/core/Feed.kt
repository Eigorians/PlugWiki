package com.eastcompany.eastsub.plugWiki.core

import com.eastcompany.eastsub.plugWiki.api.PageInfo
import io.ktor.http.ContentType
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * Atom 1.0 のフィード（`/feed.xml`、別名 `/rss10.xml`）。
 * 更新の新しいページから 50 件を返す。`_` で始まる特別なページは含めない。
 */
internal object Feed {
    const val PATH = "/feed.xml"
    const val ALIAS_PATH = "/rss10.xml"
    const val ENTRY_LIMIT = 50
    const val SUMMARY_LIMIT = 2000

    val CONTENT_TYPE: ContentType = ContentType("application", "atom+xml").withCharset(Charsets.UTF_8)

    /** Atom の本文を組み立てる */
    fun xml(wiki: PlugWikiCore): String {
        val base = wiki.config.baseUrl
        val title = escape(wiki.config.title)
        val entries = wiki.listPages()
            .sortedWith(compareByDescending<PageInfo> { it.lastModified }.thenBy { it.path })
            .take(ENTRY_LIMIT)
        val updated = entries.firstOrNull()?.lastModified ?: Instant.now()
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<feed xmlns=\"http://www.w3.org/2005/Atom\" xml:lang=\"ja\">\n")
            append("  <title>").append(title).append("</title>\n")
            append("  <link rel=\"self\" type=\"application/atom+xml\" href=\"").append(escape("$base${PATH}")).append("\"/>\n")
            append("  <link rel=\"alternate\" href=\"").append(escape("$base/")).append("\"/>\n")
            append("  <id>").append(escape("$base${PATH}")).append("</id>\n")
            append("  <author><name>").append(title).append("</name></author>\n")
            append("  <updated>").append(format(updated)).append("</updated>\n")
            for (p in entries) {
                val url = wiki.pageUrl(p.path)
                val summary = truncate(wiki.getPage(p.path).orEmpty())
                append("  <entry>\n")
                append("    <title>").append(escape(p.title)).append("</title>\n")
                append("    <link rel=\"alternate\" href=\"").append(escape(url)).append("\"/>\n")
                append("    <id>").append(escape(url)).append("</id>\n")
                append("    <updated>").append(format(p.lastModified)).append("</updated>\n")
                append("    <summary type=\"text\">").append(escape(summary)).append("</summary>\n")
                append("  </entry>\n")
            }
            append("</feed>\n")
        }
    }

    /** 先頭 2000 文字までに切り、途中なら `…` を付ける（サロゲートペアを分けない） */
    fun truncate(text: String, limit: Int = SUMMARY_LIMIT): String {
        if (text.length <= limit) return text
        var end = limit
        if (end > 0 && end < text.length && Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) end--
        return text.substring(0, end) + "…"
    }

    /** XML 1.0 で使えない制御文字を除き、`& < > " '` を実体参照にする */
    fun escape(text: String): String = buildString(text.length) {
        for (ch in text) {
            val code = ch.code
            if (code < 0x20 && ch != '\t' && ch != '\n' && ch != '\r') continue
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    private fun format(instant: Instant): String = DateTimeFormatter.ISO_INSTANT.format(instant)
}

internal suspend fun ApplicationCall.respondFeed(wiki: PlugWikiCore) {
    respondText(Feed.xml(wiki), Feed.CONTENT_TYPE)
}
