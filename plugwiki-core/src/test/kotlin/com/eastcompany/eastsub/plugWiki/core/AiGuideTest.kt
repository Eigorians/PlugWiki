package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AiGuideTest {
    @Test
    fun downloadAndButton() = testApplication {
        val dir = Files.createTempDirectory("plugwiki-guide")
        val wiki = PlugWikiCore(
            WikiConfig(pagesDir = dir, apiKey = "secret-key", title = "テスト鯖Wiki", publicUrl = "https://wiki.example.com"),
            NOPLogger.NOP_LOGGER,
        )
        wiki.putPage("ルール", "# サーバールール\n本文")
        wiki.putPage("説明", "[AI への指示書をダウンロード](/download/ai-guide.md)")
        application { wikiModule(wiki) }

        val res = client.get("/download/ai-guide.md")
        val body = res.bodyAsText()
        assertTrue(res.headers[HttpHeaders.ContentDisposition]!!.startsWith("attachment;"))
        assertContains(body, "# テスト鯖Wiki 連携ガイド（AI 向け）")
        assertContains(body, "https://wiki.example.com/api/pages")
        assertContains(body, "- `ルール` … サーバールール")
        assertFalse(body.contains("secret-key"))
        assertFalse(body.contains("{{"))

        assertContains(body, "https://wiki.example.com/download/plugwiki-api.jar")
        assertContains(body, "## プラグインに組み込む場合")
        assertContains(body, "### 手順 1：連携のしかたを決める")
        assertContains(body, "ページはいくつに分けますか？")
        assertContains(body, "プラグインの変更履歴を Wiki に自動で載せますか？（おすすめ：載せる）")
        assertContains(body, "## 変更履歴を自動で載せる場合")
        assertContains(body, "https://wiki.example.com/api/emoji")
        assertContains(body, "| :\${it.material.key.key}: \${it.name} |")
        assertContains(body, "管理者だけが使うコマンド・権限・設定手順も Wiki に載せますか？（おすすめ：載せない")

        // API の jar が配られていて、PlugWikiApi が入っている
        val jar = client.get("/download/plugwiki-api.jar")
        assertTrue(jar.headers[HttpHeaders.ContentDisposition]!!.contains("plugwiki-api.jar"))
        val entries = java.util.zip.ZipInputStream(jar.readRawBytes().inputStream()).use { zip ->
            generateSequence { zip.nextEntry?.name }.toList()
        }
        assertTrue("com/eastcompany/eastsub/plugWiki/api/PlugWikiApi.class" in entries, entries.toString())

        val page = client.get("/pages/説明").bodyAsText()
        assertContains(page, "href=\"/download/ai-guide.md\"")
        assertContains(page, "download-button")
    }
}
