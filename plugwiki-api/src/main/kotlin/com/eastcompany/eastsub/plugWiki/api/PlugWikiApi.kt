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

    /**
     * プラグインに同梱した説明ページを送る（起動時に送るもの）。
     * [putPage] と違い、Wiki で人が編集していればそちらを優先し、上書きしない。
     * 人の編集を取り込んだ内容（今のページと同じ中身、または
     * `<!-- plugwiki: <人の編集の日時> の人の編集まで取り込み済み -->` の印がある内容）を送ると、反映される。
     */
    fun publishPage(path: String, markdown: String) = putPage(path, markdown)

    /** ページを削除する。削除したら true。 */
    fun deletePage(path: String): Boolean

    /** 全ページ（`_` で始まる特別なページを除く）。 */
    fun listPages(): List<PageInfo>

    /** ページの公開 URL。 */
    fun pageUrl(path: String): String

    /**
     * 画像を保存する（png / jpg / gif / webp）。ページには `![説明](/files/パス)` と書いて貼る。
     * @throws IllegalArgumentException ファイル名・形式・サイズが不正なとき
     */
    fun putFile(path: String, data: ByteArray)

    /** 画像を削除する。削除したら true。 */
    fun deleteFile(path: String): Boolean

    /** 保存されている画像のパス一覧。 */
    fun listFiles(): List<String>

    /** 画像の公開 URL。 */
    fun fileUrl(path: String): String
}

data class PageInfo(
    val path: String,
    val title: String,
    val lastModified: Instant,
)
