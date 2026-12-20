package com.eastcompany.eastsub.plugWiki.api

import java.nio.file.Path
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

    /**
     * 配布する zip（リソースパックなど）を置く。同じ名前なら置き換える。PlugWiki 1.2.3 から。
     * 名前は `プラグイン名/ファイル名.zip` の形（例: `ResourcePackFlow/pack.zip`）。どちらも英数字と `.` `_` `-` だけ。
     * PlugWiki がこのサーバーの ID（config.yml の `server-id`）を頭に付け、サーバーとプラグインごとのフォルダーに分けて置くので、
     * 別のサーバーや別のプラグインの zip を上書きしない。
     * 戻り値の [DownloadInfo.url] と [DownloadInfo.sha1] は、そのままプレイヤーに送れる（`Player.setResourcePack` など）。
     *
     * ファイルを写して SHA-1 を計算し、中継モードではメインの Wiki へ送るので、メインスレッドでは呼ばない。
     * @throws IllegalArgumentException 名前が不正、zip でない、大きすぎるとき
     * @throws IllegalStateException 中継モードで、メインの Wiki に送れなかったとき
     */
    fun putDownload(name: String, file: Path): DownloadInfo

    /** このサーバーが配布している zip の情報（名前は `プラグイン名/ファイル名.zip`）。無ければ null。 */
    fun getDownload(name: String): DownloadInfo?

    /** このサーバーが配布している zip の配布をやめて消す。消したら true。 */
    fun deleteDownload(name: String): Boolean

    /** 配布している zip の一覧（ほかのサーバーが送ったものも含む。[DownloadInfo.server] で見分ける）。 */
    fun listDownloads(): List<DownloadInfo>
}

/**
 * 配布している zip。
 * @property server 送ったサーバーの ID（config.yml の `server-id`）
 * @property name `プラグイン名/ファイル名.zip`
 * @property url ダウンロードの URL。末尾に `?v=` で SHA-1 の頭が付くので、中身が変わると URL も変わる
 * @property sha1 中身の SHA-1（16 進の小文字 40 文字）
 * @property size バイト数
 */
data class DownloadInfo(
    val server: String,
    val name: String,
    val url: String,
    val sha1: String,
    val size: Long,
    val updatedAt: Instant,
)

data class PageInfo(
    val path: String,
    val title: String,
    val lastModified: Instant,
)
