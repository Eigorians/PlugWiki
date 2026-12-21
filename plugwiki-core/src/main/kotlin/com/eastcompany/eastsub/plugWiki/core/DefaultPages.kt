package com.eastcompany.eastsub.plugWiki.core

/** 初回起動時に作るページ。リソース名は ASCII、保存先は日本語ページ名にする。 */
internal object DefaultPages {

    private val PAGES = listOf(
        "index" to PagePaths.INDEX,
        "menu" to PagePaths.MENU,
        "syntax" to "記法ガイド",
        "shop-sample" to "サンプル/ショップ",
        "dev" to "開発者向け",
        "dev-plugin" to "開発者向け/プラグインから使う",
        "dev-http" to "開発者向け/HTTP API",
        "dev-ai" to "開発者向け/AI に編集を頼む",
    )

    /** `_menu` が無いときに使うメニュー */
    const val FALLBACK_MENU = "### メニュー\n\n- [[トップページ>index]]\n- [ページ一覧](/list)\n"

    fun install(store: PageStore) {
        for ((resource, path) in PAGES) {
            if (store.find(path) != null) continue
            val text = DefaultPages::class.java.getResourceAsStream("/plugwiki/defaults/$resource.md")
                ?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: continue
            store.write(path, text)
        }
    }

    /**
     * 起動のたびに最新にするページ（記法ガイドと開発者向け）。ページ名 → 本文。
     * トップページ・メニュー・サンプルは、それぞれの Wiki で書き換えて使うので入れない
     */
    fun guides(): List<Pair<String, String>> = PAGES.filter { it.first == "syntax" || it.first.startsWith("dev") }.mapNotNull { (resource, path) ->
        DefaultPages::class.java.getResourceAsStream("/plugwiki/defaults/$resource.md")?.use { path to it.readBytes().toString(Charsets.UTF_8) }
    }

    fun aiGuideTemplate(): String = resource("/plugwiki/ai-guide.md")

    /** 各プラグインにコピーして使う送信用のソース */
    fun clientSource(): String? =
        DefaultPages::class.java.getResourceAsStream("/plugwiki/PlugWikiClient.java")?.use { String(it.readBytes(), Charsets.UTF_8) }

    /** 他プラグインが compileOnly で使う API の jar */
    fun apiJar(): ByteArray? =
        DefaultPages::class.java.getResourceAsStream("/plugwiki/plugwiki-api.jar")?.use { it.readBytes() }

    private fun resource(name: String): String =
        DefaultPages::class.java.getResourceAsStream(name)
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            .orEmpty()

    /** この jar の版（gradle.properties の version） */
    val version: String by lazy {
        val p = java.util.Properties()
        DefaultPages::class.java.getResourceAsStream("/plugwiki/build.properties")?.use { p.load(it) }
        p.getProperty("version")?.takeUnless { it.startsWith("@") } ?: "dev"
    }

    /** GitHub で、この版の指示書があるところ。リリース版はタグ（v1.0.0）、開発版は master */
    val githubRef: String
        get() = if (version.endsWith("SNAPSHOT") || version == "dev") "master" else "v$version"

    fun css(): String = static("wiki.css")

    fun static(name: String): String =
        DefaultPages::class.java.getResourceAsStream("/plugwiki/static/$name")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            .orEmpty()
}
