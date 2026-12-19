package com.eastcompany.eastsub.plugWiki.standalone

import com.eastcompany.eastsub.plugWiki.core.PlugWikiCore
import com.eastcompany.eastsub.plugWiki.core.WikiConfig
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.security.SecureRandom
import java.util.Base64

/**
 * マイクラサーバーなしで PlugWiki を起動する（見た目の確認や独自サーバーへの移行用）。
 * 環境変数: PLUGWIKI_PORT, PLUGWIKI_DIR, PLUGWIKI_API_KEY, PLUGWIKI_TITLE, PLUGWIKI_PUBLIC_URL,
 *          PLUGWIKI_ATWIKI_MENU_URL, PLUGWIKI_ATWIKI_MENU_INTERVAL, PLUGWIKI_FILES_DIR,
 *          PLUGWIKI_MC_EMOJI, PLUGWIKI_MC_VERSION（空なら最新のリリース）, PLUGWIKI_INBOX_DIR（画像の一時置き場）
 */
fun main() {
    val log = LoggerFactory.getLogger("PlugWiki")
    val env = System.getenv()

    val apiKey = env["PLUGWIKI_API_KEY"]?.takeIf { it.isNotBlank() } ?: run {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).also {
            log.info("PLUGWIKI_API_KEY が未設定なので一時的な API キーを作成しました: {}", it)
        }
    }

    val config = WikiConfig(
        pagesDir = Path.of(env["PLUGWIKI_DIR"] ?: "pages"),
        filesDir = env["PLUGWIKI_FILES_DIR"]?.let { Path.of(it) },
        inboxDir = env["PLUGWIKI_INBOX_DIR"]?.takeIf { it.isNotBlank() }?.let { Path.of(it) },
        editSessionDays = env["PLUGWIKI_EDIT_SESSION_DAYS"]?.toIntOrNull() ?: 7,
        mcEmoji = env["PLUGWIKI_MC_EMOJI"]?.toBooleanStrictOrNull() ?: true,
        minecraftVersion = env["PLUGWIKI_MC_VERSION"].orEmpty(),
        // リソースパックのフォルダ（; 区切りで複数）
        resourcePackDirs = env["PLUGWIKI_RESOURCE_PACKS"].orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { Path.of(it) },
        apiKey = apiKey,
        port = env["PLUGWIKI_PORT"]?.toIntOrNull() ?: 8080,
        title = env["PLUGWIKI_TITLE"] ?: "PlugWiki",
        publicUrl = env["PLUGWIKI_PUBLIC_URL"].orEmpty(),
        atwikiMenuUrl = env["PLUGWIKI_ATWIKI_MENU_URL"].orEmpty(),
        atwikiMenuIntervalMinutes = env["PLUGWIKI_ATWIKI_MENU_INTERVAL"]?.toLongOrNull() ?: 5,
    )

    val wiki = PlugWikiCore(config, log)
    wiki.start()
    Runtime.getRuntime().addShutdownHook(Thread { wiki.stop() })
    Thread.currentThread().join()
}
