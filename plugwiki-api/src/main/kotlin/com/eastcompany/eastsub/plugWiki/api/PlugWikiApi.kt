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
     * @throws IllegalStateException 中継モードで、メインの Wiki に送れなかったとき。
     *   または、このサーバーが Wiki を置くはずなのに Web サーバーを起動できなかったとき（ポートが使用中など。配れないので、自分で配る）
     */
    fun putDownload(name: String, file: Path): DownloadInfo

    /**
     * プレイヤーに渡す、一時的なダウンロードの URL を作る（PlugWiki 1.2.3 から）。
     * [maxUses] 回まで、[validFor] の間だけ落とせる（既定では、これ以外の URL では落とせない）。
     * リソースパックなら、プレイヤーに送る直前に呼んで、そのまま setResourcePack などに渡す。
     * 通信せずに作るので、メインスレッドから呼んでよい。置いていない名前でも作れる（落とすと 404）。
     *
     * @param name `プラグイン名/ファイル名.zip`（このサーバーが putDownload したもの）
     * @param maxUses 1〜100。マイクラは失敗すると取り直すことがあるので、2〜3 がよい
     * @param validFor 1 秒〜1 日
     * @return URL。このサーバーが Wiki を置くはずなのに Web サーバーを起動できなかったときは null（落とせないので、自分で配る）
     */
    fun downloadUrl(name: String, maxUses: Int, validFor: java.time.Duration): String?

    /**
     * [player] に渡す一時的な URL。その人がこの URL で落とすと、[addDownloadListener] で知らせる
     * （チャットにリンクを出して、ブラウザーで落としてもらうときにも）。null なら知らせない。
     */
    fun downloadUrl(name: String, maxUses: Int, validFor: java.time.Duration, player: java.util.UUID?): String?

    /**
     * プレイヤーに出した一時的な URL（[downloadUrl] で player を付けたもの）で zip が落とされたら、[listener] を呼ぶ（PlugWiki 1.2.3 から）。
     * 知らせるのは、このサーバーが置いた zip の分だけ。最後まで送れたか（[DownloadEvent.completed]）と、落とした版の SHA-1 が入る。
     * PlugWiki のスレッドから呼ぶので、プレイヤーに何かするときはメインスレッドに移す。
     * 中継モードでは、数秒ごとにメインの Wiki に問い合わせるので、数秒遅れて届く。中継のサーバーを起動し直した直後は、
     * 1 時間以内の同じ知らせがもう一度届くことがある。
     */
    fun addDownloadListener(listener: java.util.function.Consumer<DownloadEvent>)

    fun removeDownloadListener(listener: java.util.function.Consumer<DownloadEvent>)

    /** このサーバーが配布している zip の情報（名前は `プラグイン名/ファイル名.zip`）。無ければ、または Web サーバーが動いていなくて配れないときは null。 */
    fun getDownload(name: String): DownloadInfo?

    /** このサーバーが配布している zip の配布をやめて消す。消したら true。 */
    fun deleteDownload(name: String): Boolean

    /** 配布している zip の一覧（ほかのサーバーが送ったものも含む。[DownloadInfo.server] で見分ける）。 */
    fun listDownloads(): List<DownloadInfo>

    /**
     * Wiki の `/app/<名前>/` に、プラグインの画面を出す（PlugWiki 1.2.3 から。[WikiApp] を見る）。
     * 同じ名前を登録し直すと置き換える。プラグインを止めるときは [unregisterApp] する。
     * 名前は英数字と `_` `-` だけ（1〜32 文字）。ネットワークの中でぶつからないよう、プラグイン名を使う。
     * 中継モードでは、メインの Wiki につながるまで（数秒）は「サーバーにつながっていません」と出る。
     * @throws IllegalArgumentException 名前が不正なとき
     */
    fun registerApp(name: String, app: WikiApp)

    /** [registerApp] した画面をやめる。 */
    fun unregisterApp(name: String)

    /** 画面の公開 URL（`<Wiki の URL>/app/<名前>/`）。 */
    fun appUrl(name: String): String
}

/**
 * 配布している zip。
 * @property server 送ったサーバーの ID（config.yml の `server-id`）
 * @property name `プラグイン名/ファイル名.zip`
 * @property url ダウンロードの URL（署名なし）。末尾に `?v=` で SHA-1 の頭が付くので、中身が変わると URL も変わる。
 *   既定では署名の無い URL では落とせないので、プレイヤーには [PlugWikiApi.downloadUrl] で作った URL を渡す
 * @property sha1 中身の SHA-1（16 進の小文字 40 文字）
 * @property size バイト数
 */
/**
 * プレイヤーに出した一時的な URL で、zip が落とされた。
 * @property server zip を置いたサーバーの ID
 * @property name `プラグイン名/ファイル名.zip`
 * @property player URL を出したプレイヤー（使ったのが本人とは限らない。URL を貼られれば別の人のこともある）
 * @property sha1 落とした版の SHA-1。パックを入れ替えたあと、古い版を持っている人を見分けるのに使う
 * @property completed 最後まで送れたか（false なら途中で切れた）
 * @property bytes 送ったバイト数
 * @property at 送り終えた（切れた）日時
 */
data class DownloadEvent(
    val server: String,
    val name: String,
    val player: java.util.UUID,
    val sha1: String,
    val completed: Boolean,
    val bytes: Long,
    val at: Instant,
)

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
