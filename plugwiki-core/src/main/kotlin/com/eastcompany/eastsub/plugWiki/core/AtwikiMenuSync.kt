package com.eastcompany.eastsub.plugWiki.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.slf4j.Logger
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * atwiki の記事メニューを定期的に取得して `_menu.md` に書き込む。
 * 取得に失敗したときは今のメニューをそのまま残す。中身が変わったときだけ書き込む。
 */
internal class AtwikiMenuSync(
    private val url: String,
    private val intervalMinutes: Long,
    private val store: PageStore,
    private val log: Logger,
) {
    private val http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    private var executor: ScheduledExecutorService? = null

    fun start() {
        executor = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "PlugWiki-atwiki-menu").apply { isDaemon = true }
        }.also {
            it.scheduleWithFixedDelay(::syncSafely, 0, intervalMinutes.coerceAtLeast(1), TimeUnit.MINUTES)
        }
        log.info("atwiki の記事メニューを {} 分ごとに取り込みます: {}", intervalMinutes, url)
    }

    fun stop() {
        executor?.shutdownNow()
        executor = null
    }

    private fun syncSafely() {
        try {
            sync()
        } catch (e: Exception) {
            log.warn("atwiki の記事メニューを取得できませんでした（今のメニューのままにします）: {}", e.toString())
        }
    }

    /** @return 書き換えたら true */
    fun sync(): Boolean {
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(20))
            .header("User-Agent", USER_AGENT)
            .GET()
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "HTTP ${response.statusCode()}" }

        val markdown = convert(response.body(), url)
            ?: error("記事メニューが見つかりませんでした")
        if (store.read(PagePaths.MENU) == markdown) return false
        store.write(PagePaths.MENU, markdown)
        log.info("atwiki の記事メニューを取り込みました")
        return true
    }

    companion object {
        const val USER_AGENT = "PlugWiki/1.0 (menu sync)"

        /**
         * atwiki のページ HTML から記事メニューを取り出して PlugWiki の記法にする。
         * メニュー用ページ（pages/2.html など）なら本文、普通のページなら左の記事メニューを使う。
         */
        fun convert(html: String, baseUrl: String): String? {
            val doc = Jsoup.parse(html, baseUrl)
            val root = doc.selectFirst("#menubar.atwiki-contents") ?: doc.selectFirst("#wikibody") ?: return null
            val out = MenuWriter()
            out.children(root)
            return out.result().takeIf { it.isNotBlank() }
        }
    }

    private class MenuWriter {
        private val lines = mutableListOf<String>()

        fun result(): String = lines.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim() + "\n"

        fun children(parent: Element) = parent.childNodes().forEach(::node)

        private fun node(n: Node) {
            when (n) {
                is TextNode -> {} // ┣ ┗ や改行などの飾りは捨てる
                is Element -> element(n)
            }
        }

        private fun element(e: Element) {
            when (e.tagName()) {
                "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    blank()
                    lines += "### " + e.text().trim()
                    blank()
                }

                "a" -> link(e)

                "table" -> if (e.hasClass("atwiki_plugin_region")) region(e) else children(e)

                "script", "style" -> {}

                else -> children(e)
            }
        }

        /** atwiki の #region（+ で開く折りたたみ）。中身は 3 つ目の td にある */
        private fun region(table: Element) {
            val content = table.select("td").lastOrNull() ?: return
            blank()
            lines += "#region"
            children(content)
            lines += "#endregion"
            blank()
        }

        private fun link(a: Element) {
            val label = a.text().trim().ifEmpty { return }
            val href = a.absUrl("href")
            // 「※ここを編集」などの編集用リンクは入れない
            if (href.contains("/pedit/") || href.contains("/editx")) return
            lines += if (href.startsWith("http")) "- [[${label.replace(">", "＞")}>$href]]" else "- $label"
        }

        private fun blank() {
            if (lines.isNotEmpty() && lines.last().isNotEmpty()) lines += ""
        }
    }
}
