package com.eastcompany.eastsub.plugWiki.api

import java.time.Instant

/**
 * 他のプラグインから PlugWiki のページを操作するための API。
 *
 * Paper では ServicesManager から取得する:
 * ```
 * val wiki = server.servicesManager.load(PlugWikiApi::class.java)
 * wiki?.putPage("shop/weapons", "# 武器ショップ\n...")
 * ```
 *
 * ページ名は `/` 区切りで階層にできる（例: `shop/weapons`）。
 * `_` で始まるページ（`_menu` など）は特別なページで、ページ一覧には出ない。
 */
interface PlugWikiApi {

    /** ページ本文（Markdown）。存在しなければ null。 */
    fun getPage(path: String): String?

    /**
     * ページを作成、または上書きする。
     * @throws IllegalArgumentException ページ名が不正なとき
     */
    fun putPage(path: String, markdown: String)

    /** ページを削除する。削除したら true。 */
    fun deletePage(path: String): Boolean

    /** 全ページ（`_` で始まる特別なページを除く）。 */
    fun listPages(): List<PageInfo>

    /** ページの公開 URL。 */
    fun pageUrl(path: String): String
}

data class PageInfo(
    val path: String,
    val title: String,
    val lastModified: Instant,
)
