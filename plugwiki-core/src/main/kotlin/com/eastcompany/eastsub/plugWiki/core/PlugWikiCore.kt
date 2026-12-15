package com.eastcompany.eastsub.plugWiki.core

import com.eastcompany.eastsub.plugWiki.api.PageInfo
import com.eastcompany.eastsub.plugWiki.api.PlugWikiApi
import org.slf4j.Logger
import java.time.Instant

/**
 * Wiki 本体。Paper / Velocity / 単体起動のどこからでも同じように使う。
 * プラットフォーム側は [start] / [stop] / [reconfigure] を呼ぶだけ。
 */
class PlugWikiCore(config: WikiConfig, private val log: Logger) : PlugWikiApi {

    @Volatile
    var config: WikiConfig = config
        private set

    @Volatile
    private var store = PageStore(config.pagesDir)

    @Volatile
    private var renderer = newRenderer(config)

    private var server: WikiServer? = null
    private var menuSync: AtwikiMenuSync? = null

    @Synchronized
    fun start() {
        if (store.isEmpty()) {
            DefaultPages.install(store)
            log.info("初期ページを {} に作成しました", store.root)
        }
        try {
            server = WikiServer(this).also { it.start() }
            log.info("PlugWiki を起動しました: {}/", config.baseUrl)
        } catch (e: Exception) {
            server = null
            log.error("Web サーバーを起動できませんでした（{}:{}）。ポートが使用中でないか確認してください", config.host, config.port, e)
        }
        if (config.atwikiMenuUrl.isNotBlank()) {
            menuSync = AtwikiMenuSync(config.atwikiMenuUrl, config.atwikiMenuIntervalMinutes, store, log).also { it.start() }
        }
    }

    @Synchronized
    fun stop() {
        menuSync?.stop()
        menuSync = null
        server?.stop()
        server = null
    }

    /** 設定を読み直して Web サーバーを再起動する */
    @Synchronized
    fun reconfigure(newConfig: WikiConfig) {
        stop()
        config = newConfig
        store = PageStore(newConfig.pagesDir)
        renderer = newRenderer(newConfig)
        start()
    }

    val isRunning: Boolean get() = server != null

    // ---- PlugWikiApi ----

    override fun getPage(path: String): String? = PagePaths.normalize(path)?.let { store.read(it) }

    override fun putPage(path: String, markdown: String) = store.write(PagePaths.require(path), markdown)

    override fun deletePage(path: String): Boolean = PagePaths.normalize(path)?.let { store.delete(it) } ?: false

    override fun listPages(): List<PageInfo> =
        store.list()
            .filterNot { PagePaths.isSpecial(it.path) }
            .map { PageInfo(it.path, titleOf(it.path, store.read(it.path)), it.lastModified) }

    override fun pageUrl(path: String): String = config.baseUrl + PagePaths.urlPath(PagePaths.require(path))

    // ---- 表示用 ----

    internal data class RenderedPage(val path: String, val title: String, val html: String, val lastModified: Instant)

    internal data class Chrome(
        val siteTitle: String,
        val menuHtml: String,
        val rightMenuHtml: String?,
        val recent: List<PageInfo>,
    )

    internal fun pageExists(path: String): Boolean = store.find(path) != null

    internal fun renderPage(path: String): RenderedPage? {
        val text = store.read(path) ?: return null
        val rendered = renderer.render(text, takeTitle = true)
        return RenderedPage(
            path = path,
            title = rendered.title ?: defaultTitle(path),
            html = rendered.html,
            lastModified = store.lastModified(path) ?: Instant.now(),
        )
    }

    internal fun chrome(): Chrome {
        val menu = store.read(PagePaths.MENU)?.let { renderer.render(it, takeTitle = false).html }
            ?: renderer.render(DefaultPages.FALLBACK_MENU, takeTitle = false).html
        val right = store.read(PagePaths.RIGHT_MENU)?.let { renderer.render(it, takeTitle = false).html }
        val recent = listPages().sortedByDescending { it.lastModified }.take(config.recentCount)
        return Chrome(config.title, menu, right, recent)
    }

    private fun titleOf(path: String, text: String?): String =
        text?.let(MarkdownRenderer::extractTitle) ?: defaultTitle(path)

    private fun defaultTitle(path: String): String =
        if (path == PagePaths.INDEX) "トップページ" else path.substringAfterLast('/')

    private fun newRenderer(c: WikiConfig) = MarkdownRenderer(c.allowHtml) { pageExists(it) }
}
