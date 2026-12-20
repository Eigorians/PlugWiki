package com.eastcompany.eastsub.plugWiki.standalone

import com.eastcompany.eastsub.plugWiki.core.PlugWikiCore
import com.eastcompany.eastsub.plugWiki.core.WikiConfig
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.util.Base64
import kotlin.system.exitProcess

/**
 * マイクラサーバーなしで PlugWiki を起動する（独立サーバー）。
 *
 * 設定は、環境変数か設定ファイル plugwiki.properties（PLUGWIKI_CONFIG で場所を変えられる）に書く。両方にあればファイルが勝つ。
 * 初回起動時にファイルの雛形を作るので、書ける項目はそちらを見る。
 * メモリの上限は java の -Xmx で付ける（README の「マイクラと切り離して動かす」）。
 *
 * 中継モードの Paper / Velocity から、/plugwiki remote <status|reload|restart|update|rollback> で管理できる（StandaloneAdmin）。
 */
fun main() {
    val log = LoggerFactory.getLogger("PlugWiki")
    val env = System.getenv()
    val file = StandaloneConfig.file(env)
    StandaloneConfig.writeTemplate(file)

    var values = StandaloneConfig.values(env, file)
    val apiKey = values["PLUGWIKI_API_KEY"]?.takeIf { it.isNotBlank() } ?: run {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).also {
            StandaloneConfig.saveApiKey(file, it)
            log.info("API キーを作って {} に書きました（中継のサーバーの config.yml の api-key に同じものを書いてください）", file.toAbsolutePath())
            values = StandaloneConfig.values(env, file)
        }
    }

    // この Wiki（ネットワーク）の ID。無ければ作って書き足す
    if (values["PLUGWIKI_HOST_ID"].isNullOrBlank()) {
        val id = WikiConfig.newId("host")
        StandaloneConfig.saveValue(file, "PLUGWIKI_HOST_ID", id)
        log.info("この Wiki の ID を「{}」にして {} に書きました", id, file.toAbsolutePath())
        values = StandaloneConfig.values(env, file)
    }

    val config = try {
        StandaloneConfig.toWikiConfig(values, apiKey)
    } catch (e: IllegalArgumentException) {
        log.error("設定に間違いがあります（{}）: {}", file.toAbsolutePath(), e.message)
        exitProcess(1)
    }

    val wiki = PlugWikiCore(config, log)
    val jar = ownJar()
    val version = jar?.let { StandaloneAdmin.jarVersion(it) } ?: "dev"
    wiki.remoteAdmin = StandaloneAdmin(
        wiki = wiki,
        log = log,
        reloadConfig = {
            val v = StandaloneConfig.values(env, file)
            val key = v["PLUGWIKI_API_KEY"]?.takeIf { it.isNotBlank() } ?: wiki.config.apiKey
            StandaloneConfig.toWikiConfig(v, key)
        },
        settings = { System.getenv() + StandaloneConfig.values(env, file) },
        jar = jar,
        version = version,
    )
    log.info("PlugWiki 独立サーバー v{}（設定: {}）", version, file.toAbsolutePath())
    wiki.start()
    Runtime.getRuntime().addShutdownHook(Thread { wiki.stop() })
    Thread.currentThread().join()
}

/** 1 つにまとめた jar（PlugWiki-Standalone.jar）で動いていれば、その場所 */
private fun ownJar(): Path? = runCatching {
    val p = Path.of(StandaloneAdmin::class.java.protectionDomain.codeSource.location.toURI())
    p.takeIf { Files.isRegularFile(it) && StandaloneAdmin.jarTitle(it) == StandaloneAdmin.TITLE }
}.getOrNull()
