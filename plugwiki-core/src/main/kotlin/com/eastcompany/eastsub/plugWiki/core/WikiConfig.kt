package com.eastcompany.eastsub.plugWiki.core

import java.nio.file.Path

data class WikiConfig(
    /** server: このサーバーで Wiki を公開する / relay: 受け取ったページをメインの Wiki へ送る */
    val mode: Mode = Mode.SERVER,
    /** 中継モードの送り先（メインの Wiki の public-url） */
    val relayUrl: String = "",
    /** 中継モードで送れなかったときに送り直す間隔（秒） */
    val relayRetrySeconds: Long = 30,
    val pagesDir: Path,
    /** 画像の保存先。null ならページの保存先の隣の files フォルダ */
    val filesDir: Path? = null,
    /** 画像の一時置き場。null ならページの保存先の隣の image-inbox フォルダ（容量の大きい HDD に置いてもよい） */
    val inboxDir: Path? = null,
    /** 画像 1 枚の上限（MB） */
    val maxFileMb: Int = 5,
    /** ゲーム内の `/plugwiki edit` のリンクで付ける、Web で編集できる許可の日数 */
    val editSessionDays: Int = 7,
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
    /** Minecraft の画像を絵文字（`:diamond:`）に使うか */
    val mcEmoji: Boolean = true,
    /** 画像を取得する Minecraft のバージョン。空なら最新のリリース */
    val minecraftVersion: String = "",
    /** 画像の保存先。null ならページの保存先の隣の textures フォルダ */
    val texturesDir: Path? = null,
    /** PlugWiki 本体の jar。あれば /download/PlugWiki.jar で配る（連携するプラグインのテスト用） */
    val pluginJar: Path? = null,
    /** アイテムを絵文字にするリソースパックの zip を入れるフォルダ（zip は読むだけ。フォルダは無ければ作る）。上にあるものが優先 */
    val resourcePackDirs: List<Path> = emptyList(),
) {
    enum class Mode { SERVER, RELAY }

    companion object {
        /** リソースパックの zip を読むフォルダ（プラグインのフォルダの中）。設定に書いていないときに使う */
        val DEFAULT_PACK_DIRS = listOf("resourcepacks", "addon")
    }

    val resolvedTexturesDir: Path
        get() = texturesDir ?: pagesDir.toAbsolutePath().normalize().resolveSibling("textures")

    val resolvedFilesDir: Path
        get() = filesDir ?: pagesDir.toAbsolutePath().normalize().resolveSibling("files")

    /** /plugwiki image で入れた画像の一時置き場 */
    val resolvedInboxDir: Path
        get() = inboxDir?.toAbsolutePath()?.normalize() ?: pagesDir.toAbsolutePath().normalize().resolveSibling("image-inbox")

    /** リソースパックの絵文字を描いて保存しておく場所（リソースパックのフォルダとは別） */
    val resolvedPackEmojiDir: Path
        get() = pagesDir.toAbsolutePath().normalize().resolveSibling("pack-emoji")

    val baseUrl: String
        get() = publicUrl.ifBlank { "http://localhost:$port" }.trimEnd('/')
}
