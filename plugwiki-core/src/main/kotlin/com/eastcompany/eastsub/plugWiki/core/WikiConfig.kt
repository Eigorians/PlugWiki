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
    /** ゲーム内の `/plugwiki login` のリンクで付ける、Web で編集できる許可の日数 */
    val editSessionDays: Int = 7,
    /**
     * いつも管理者として扱うプレイヤー名（大文字・小文字は区別しない）。ふだんは、リンクを出したサーバーの
     * plugwiki.admin の権限で決まる。これは、権限を渡せるサーバーがないときの予備
     */
    val admins: Set<String> = emptySet(),
    val apiKey: String,
    val host: String = "0.0.0.0",
    val port: Int = 8080,
    val title: String = "PlugWiki",
    /** 外部から見た URL（例: https://wiki.example.com）。空なら http://localhost:port */
    val publicUrl: String = "",
    /**
     * 家の中（同じ LAN・同じマシン）から入っているプレイヤーに渡す URL（例: http://192.168.1.10:8080）。空なら使わない。
     * 家庭用ルーターは中から自分の外向きの URL に入れないことが多いので、その人にだけこちらを渡す
     */
    val localUrl: String = "",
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
    /** 1 つの IP から 1 分間に受け付けるページの数（画像・CSS・JS と、API キー付きのプラグインからの通信は数えない）。0 で制限しない */
    val rateLimitPerMinute: Int = 120,
    /** 1 つの IP から 1 分間に受け付ける、編集画面のプレビューと保存の数。0 で制限しない */
    val previewLimitPerMinute: Int = 60,
    /** ページを描く処理を同時にいくつまで動かすか（アクセスが集中しても CPU を使い切らないように）。0 で制限しない */
    val maxConcurrentRenders: Int = 2,
    /** 配布する zip（putDownload）の置き場。null ならページの保存先の隣の downloads フォルダ */
    val downloadsDir: Path? = null,
    /** 配布する zip 1 つの上限（MB） */
    val maxDownloadMb: Int = 100,
    /** 1 つの IP から 1 分間に受け付ける zip のダウンロードの数。0 で制限しない */
    val downloadLimitPerMinute: Int = 10,
    /** 配る zip は、プラグインが出した一時的な URL（downloadUrl）でしか落とせないようにする */
    val downloadRequireToken: Boolean = true,
    /** このサーバーの ID。配る zip の置き場（`サーバー ID/プラグイン名/…`）に使い、どのサーバーが送ったかを見分ける */
    val serverId: String = "main",
    /**
     * このサーバーの優先度。同じページ（やファイル）を複数のサーバーのプラグインが書いたら、大きいサーバーの内容を残す。
     * 同じなら Wiki のあるサーバーが勝ち、中継のサーバーどうしなら後から書いた方
     */
    val priority: Int = 0,
    /**
     * この Wiki（ネットワーク）の ID。メインの Wiki だけが使う。GitHub に上げる zip を、ネットワークごとのリリースに分ける
     * （1 つのリポジトリをほかのネットワークと使っても混ざらないように）
     */
    val hostId: String = "main",
    /** 配る zip を上げる GitHub のリポジトリ（owner/name。private がおすすめ）。空なら上げない */
    val githubRepo: String = "",
    /** そのリポジトリにだけ書ける GitHub のトークン（fine-grained token の Contents: Read and write） */
    val githubToken: String = "",
    /** 1 つの zip について GitHub に残す版の数（今の版を含む） */
    val githubKeep: Int = 2,
    /** GitHub が最新か確かめる間隔（時間） */
    val githubCheckHours: Long = 5,
) {
    enum class Mode { SERVER, RELAY }

    companion object {
        /** リソースパックの zip を読むフォルダ（プラグインのフォルダの中）。設定に書いていないときに使う */
        /** server-id として使えるか（英数字と . _ - で 64 文字まで） */
        fun validServerId(id: String): Boolean = DownloadStore.validServerId(id)

        const val SERVER_ID_RULE = DownloadStore.SERVER_ID_RULE

        /** host-id として使えるか（server-id と同じ決まり） */
        fun validHostId(id: String): Boolean = DownloadStore.validServerId(id)

        const val HOST_ID_RULE = "host-id は英数字と . _ - で、64 文字まで（例: a-server）"

        /** 新しい ID（例: host-8f3a21） */
        fun newId(prefix: String): String =
            prefix + "-" + java.util.HexFormat.of().formatHex(ByteArray(3).also { java.security.SecureRandom().nextBytes(it) })

        /** GitHub のリポジトリの書き方（owner/name） */
        val GITHUB_REPO = Regex("^[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}$")
    }

    val resolvedTexturesDir: Path
        get() = texturesDir ?: pagesDir.toAbsolutePath().normalize().resolveSibling("textures")

    val resolvedDownloadsDir: Path
        get() = downloadsDir?.toAbsolutePath()?.normalize() ?: pagesDir.toAbsolutePath().normalize().resolveSibling("downloads")

    val resolvedFilesDir: Path
        get() = filesDir ?: pagesDir.toAbsolutePath().normalize().resolveSibling("files")

    /** /plugwiki image で入れた画像の一時置き場 */
    val resolvedInboxDir: Path
        get() = inboxDir?.toAbsolutePath()?.normalize() ?: pagesDir.toAbsolutePath().normalize().resolveSibling("image-inbox")

    /** リソースパックの絵文字を描いて保存しておく場所（配る zip の置き場とは別） */
    val resolvedPackEmojiDir: Path
        get() = pagesDir.toAbsolutePath().normalize().resolveSibling("pack-emoji")

    val baseUrl: String
        get() = publicUrl.ifBlank { "http://localhost:$port" }.trimEnd('/')
}
