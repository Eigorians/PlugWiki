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

    @Volatile
    private var files = newFileStore(config)

    private var server: WikiServer? = null
    private var menuSync: AtwikiMenuSync? = null

    @Volatile
    private var textures: McTextures? = null

    internal fun textures(): McTextures? = textures

    @Synchronized
    fun start() {
        if (config.mcEmoji) {
            textures = McTextures(config.resolvedTexturesDir, config.minecraftVersion, log).also { it.start() }
        }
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
        textures?.stop()
        textures = null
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
        files = newFileStore(newConfig)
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

    override fun putFile(path: String, data: ByteArray) = files.write(path, data)

    override fun deleteFile(path: String): Boolean = files.delete(path)

    override fun listFiles(): List<String> = files.list().map { it.path }

    override fun fileUrl(path: String): String =
        config.baseUrl + PagePaths.fileUrlPath(files.normalize(path) ?: throw IllegalArgumentException("不正なファイル名です: $path"))

    internal fun fileStore(): FileStore = files

    // ---- 表示用 ----

    internal data class RenderedPage(val path: String, val title: String, val html: String, val lastModified: Instant)

    internal data class Chrome(
        val siteTitle: String,
        val menuHtml: String,
        val rightMenuHtml: String?,
        val recent: List<PageInfo>,
    )

    /**
     * ダウンロード用の AI 指示書。`_aiguide` ページがあればそれを、無ければ同梱のひな形を使い、
     * {{WIKI_URL}} / {{WIKI_TITLE}} / {{PAGES}} を埋める。API キーは入れない。
     */
    internal fun aiGuide(): String {
        val template = store.read(PagePaths.AI_GUIDE) ?: DefaultPages.aiGuideTemplate()
        val pages = listPages().sortedBy { it.path }
            .joinToString("\n") { "- `${it.path}` … ${it.title}" }
            .ifEmpty { "（まだありません）" }
        return template
            .replace("{{WIKI_URL}}", config.baseUrl)
            .replace("{{WIKI_TITLE}}", config.title)
            .replace("{{PLUGIN_JAR}}", pluginJar()?.let { "`${config.baseUrl}${PagePaths.PLUGIN_JAR_DOWNLOAD}`（この Wiki と同じ版）か `${PagePaths.GITHUB_RELEASE_JAR}`" }
                ?: "`${PagePaths.GITHUB_RELEASE_JAR}`")
            .replace("{{PAGES}}", pages)
    }

    /** 配れる PlugWiki 本体の jar（Paper で動いているときだけ） */
    internal fun pluginJar(): java.nio.file.Path? =
        config.pluginJar?.takeIf { java.nio.file.Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar") }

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

    private fun newFileStore(c: WikiConfig) = FileStore(c.resolvedFilesDir, c.maxFileMb.toLong() * 1024 * 1024)

    private fun newRenderer(c: WikiConfig) =
        MarkdownRenderer(c.allowHtml, pageExists = { pageExists(it) }, emojiExists = { textures?.has(it) == true },
            pagePaths = { store.list().map { it.path }.filterNot(PagePaths::isSpecial) },
        )
}
