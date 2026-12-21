package com.eastcompany.eastsub.plugWiki.standalone

import com.eastcompany.eastsub.plugWiki.core.WikiConfig
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * 独立サーバーの設定。環境変数と、設定ファイル（既定 plugwiki.properties）の両方から読む。両方にあればファイルが勝つ。
 * ファイルは /plugwiki remote reload で読み直せる（環境変数は、プロセスが動いている間は変えられない）。
 */
internal object StandaloneConfig {
    const val DEFAULT_FILE = "plugwiki.properties"

    /** 設定ファイルの場所（PLUGWIKI_CONFIG で変えられる） */
    fun file(env: Map<String, String>): Path = Path.of(env["PLUGWIKI_CONFIG"]?.takeIf { it.isNotBlank() } ?: DEFAULT_FILE)

    /** 環境変数とファイルを合わせた値 */
    fun values(env: Map<String, String>, file: Path): Map<String, String> {
        val merged = env.filterKeys { it.startsWith("PLUGWIKI_") }.toMutableMap()
        if (Files.isRegularFile(file)) {
            val p = Properties()
            Files.newBufferedReader(file, Charsets.UTF_8).use { p.load(it) }
            for (k in p.stringPropertyNames()) merged[k.trim()] = p.getProperty(k).trim()
        }
        return merged
    }

    /** 設定ファイルが無ければ、書ける項目を説明した雛形を作る */
    fun writeTemplate(file: Path) {
        if (Files.exists(file)) return
        file.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        Files.writeString(file, TEMPLATE, Charsets.UTF_8)
    }

    /** API キーをファイルに書き足す（作ったキーを次の起動でも使うため） */
    fun saveApiKey(file: Path, key: String) = saveValue(file, "PLUGWIKI_API_KEY", key)

    /** [key] の行を書き換える（無ければ書き足す） */
    fun saveValue(file: Path, key: String, value: String) {
        val text = if (Files.exists(file)) Files.readString(file, Charsets.UTF_8) else ""
        val lines = text.lines().toMutableList()
        val i = lines.indexOfFirst { it.trimStart().startsWith(key) && !it.trimStart().startsWith("#") }
        if (i >= 0) lines[i] = "$key=$value" else lines.add(lines.size - if (lines.lastOrNull()?.isEmpty() == true) 1 else 0, "$key=$value")
        Files.writeString(file, lines.joinToString("\n"), Charsets.UTF_8)
    }

    fun toWikiConfig(v: Map<String, String>, apiKey: String): WikiConfig {
        fun s(k: String) = v[k]?.takeIf { it.isNotBlank() }
        fun i(k: String, d: Int) = s(k)?.let { it.toIntOrNull() ?: throw IllegalArgumentException("$k は数字で書いてください: $it") } ?: d
        fun l(k: String, d: Long) = s(k)?.let { it.toLongOrNull() ?: throw IllegalArgumentException("$k は数字で書いてください: $it") } ?: d
        val serverId = s("PLUGWIKI_SERVER_ID") ?: "main"
        require(WikiConfig.validServerId(serverId)) { "PLUGWIKI_SERVER_ID: " + WikiConfig.SERVER_ID_RULE }
        return WikiConfig(
            pagesDir = Path.of(s("PLUGWIKI_DIR") ?: "pages"),
            filesDir = s("PLUGWIKI_FILES_DIR")?.let { Path.of(it) },
            inboxDir = s("PLUGWIKI_INBOX_DIR")?.let { Path.of(it) },
            editSessionDays = i("PLUGWIKI_EDIT_SESSION_DAYS", 7),
            // いつも管理者として扱うプレイヤー名（, 区切り）。ふだんはリンクを出したサーバーの plugwiki.admin で決まる
            admins = s("PLUGWIKI_ADMINS").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
            mcEmoji = s("PLUGWIKI_MC_EMOJI")?.toBooleanStrictOrNull() ?: true,
            minecraftVersion = s("PLUGWIKI_MC_VERSION").orEmpty(),
            // リソースパックのフォルダ（; 区切りで複数）
            resourcePackDirs = s("PLUGWIKI_RESOURCE_PACKS").orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { Path.of(it) },
            apiKey = apiKey,
            host = s("PLUGWIKI_HOST") ?: "0.0.0.0",
            port = i("PLUGWIKI_PORT", 8080),
            title = s("PLUGWIKI_TITLE") ?: "PlugWiki",
            publicUrl = s("PLUGWIKI_PUBLIC_URL").orEmpty(),
            atwikiMenuUrl = s("PLUGWIKI_ATWIKI_MENU_URL").orEmpty(),
            atwikiMenuIntervalMinutes = l("PLUGWIKI_ATWIKI_MENU_INTERVAL", 5),
            rateLimitPerMinute = i("PLUGWIKI_RATE_LIMIT", 120),
            previewLimitPerMinute = i("PLUGWIKI_PREVIEW_LIMIT", 60),
            maxConcurrentRenders = i("PLUGWIKI_MAX_RENDERS", 2),
            downloadsDir = s("PLUGWIKI_DOWNLOADS_DIR")?.let { Path.of(it) },
            maxDownloadMb = i("PLUGWIKI_MAX_DOWNLOAD_MB", 100),
            downloadLimitPerMinute = i("PLUGWIKI_DOWNLOAD_LIMIT", 10),
            downloadRequireToken = s("PLUGWIKI_DOWNLOAD_REQUIRE_TOKEN")?.toBooleanStrictOrNull() ?: true,
            serverId = serverId,
            hostId = (s("PLUGWIKI_HOST_ID") ?: "main").also { require(WikiConfig.validHostId(it)) { "PLUGWIKI_HOST_ID: " + WikiConfig.HOST_ID_RULE } },
            githubRepo = s("PLUGWIKI_GITHUB_REPO").orEmpty(),
            githubToken = s("PLUGWIKI_GITHUB_TOKEN").orEmpty(),
            githubKeep = i("PLUGWIKI_GITHUB_KEEP", 2),
            githubCheckHours = l("PLUGWIKI_GITHUB_CHECK_HOURS", 5),
        )
    }

    private val TEMPLATE = """
        # PlugWiki 独立サーバーの設定（UTF-8）。行の頭の # を消して書く。
        # 環境変数でも同じ名前で書ける。両方にあれば、このファイルが勝つ。
        # 書き換えたら、マイクラで /plugwiki remote reload（Velocity は /vwiki remote reload）で読み直せる。

        # 書き込み用の API キー。空なら初回起動時に作って、ここに書き足す。中継のサーバーの config.yml の api-key と同じにする
        #PLUGWIKI_API_KEY=

        # Web サーバー
        #PLUGWIKI_HOST=0.0.0.0
        #PLUGWIKI_PORT=8080
        #PLUGWIKI_TITLE=PlugWiki
        # 外から見た URL（例: https://wiki.example.com）
        #PLUGWIKI_PUBLIC_URL=

        # データの置き場
        #PLUGWIKI_DIR=pages
        #PLUGWIKI_FILES_DIR=
        #PLUGWIKI_INBOX_DIR=
        #PLUGWIKI_DOWNLOADS_DIR=

        # このサーバーの ID（配る zip の置き場に使う）
        #PLUGWIKI_SERVER_ID=main
        # この Wiki（ネットワーク）の ID。空なら初回起動時に作って、ここに書き足す（GitHub に上げる zip をネットワークごとに分ける）
        #PLUGWIKI_HOST_ID=

        # 配る zip を GitHub のリリースにも上げて、そこから配る（回線を節約する）。空なら上げない
        # リポジトリは zip 専用に作る（private がおすすめ）。コミットを 1 つ（README など）入れておくこと
        #PLUGWIKI_GITHUB_REPO=owner/packs
        # そのリポジトリだけに書ける fine-grained token（Contents: Read and write）。人に見せない
        #PLUGWIKI_GITHUB_TOKEN=
        # 1 つの zip について GitHub に残す版の数（今の版を含む）
        #PLUGWIKI_GITHUB_KEEP=2
        # GitHub が最新か確かめる間隔（時間）
        #PLUGWIKI_GITHUB_CHECK_HOURS=5

        # アクセスの制限（1 つの IP から 1 分間に。ダウンロードは同じ zip を）
        #PLUGWIKI_RATE_LIMIT=120
        #PLUGWIKI_PREVIEW_LIMIT=60
        #PLUGWIKI_DOWNLOAD_LIMIT=10
        # 配る zip は、プラグインが出した一時的な URL でしか落とせないようにする
        #PLUGWIKI_DOWNLOAD_REQUIRE_TOKEN=true
        # ページを同時に描く数
        #PLUGWIKI_MAX_RENDERS=2
        # 配る zip 1 つの上限（MB）
        #PLUGWIKI_MAX_DOWNLOAD_MB=100

        # 絵文字とテクスチャ
        #PLUGWIKI_MC_EMOJI=true
        #PLUGWIKI_MC_VERSION=
        # リソースパックのフォルダ（; 区切り）
        #PLUGWIKI_RESOURCE_PACKS=

        # atwiki のメニューを取り込む
        #PLUGWIKI_ATWIKI_MENU_URL=
        #PLUGWIKI_ATWIKI_MENU_INTERVAL=5
        #PLUGWIKI_EDIT_SESSION_DAYS=7

        # Web で管理者として扱う人。ふつうは書かなくてよい（/wiki edit のリンクを出したサーバーで
        # plugwiki.admin を持っている人が、自動で管理者になる）。つながるサーバーがないときの予備（, 区切り）
        #PLUGWIKI_ADMINS=

        # /plugwiki remote update で取りに行く GitHub のリポジトリ
        #PLUGWIKI_UPDATE_REPO=a-server-dev/PlugWiki
        # ほかの仕組み（Docker の restart など）が、終了コード 75 で起動し直してくれるなら true。
        # 書かなくても restart / update / rollback は使える（systemd でも起動スクリプトでもないときは、自分で新しいプロセスを立ち上げる）
        #PLUGWIKI_SUPERVISED=false
    """.trimIndent() + "\n"
}
