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
        // 置き換え漏れが無い（{{root}} はプラグイン側で置き換える目印なので残る）
        assertFalse(Regex("""\{\{(?!root}})""").containsMatchIn(body), body)

        assertContains(body, "https://wiki.example.com/download/PlugWikiClient.java")
        assertContains(body, "## プラグインに組み込む")
        assertContains(body, "### 手順 1：Wiki に載せるものを決める")
        assertContains(body, "ページはいくつに分けますか？")
        assertContains(body, "管理者だけが使うコマンド・権限・設定手順も Wiki に載せますか？（おすすめ：載せない")
        assertContains(body, "API キーは使わない・聞かない")
        assertContains(body, "https://wiki.example.com/api/emoji")
        assertFalse(body.contains("Authorization: Bearer"))
        // Paper の外では本体の jar は無いので、GitHub だけを案内する
        assertContains(body, PagePaths.GITHUB_RELEASE_JAR)
        assertFalse(body.contains("https://wiki.example.com/download/PlugWiki.jar"))
        assertTrue(client.get("/download/PlugWiki.jar").status == io.ktor.http.HttpStatusCode.NotFound)

        // 各プラグインにコピーする送信用のソースが配られている
        val source = client.get("/download/PlugWikiClient.java")
        assertContains(source.headers[HttpHeaders.ContentDisposition]!!, "PlugWikiClient.java")
        assertContains(source.bodyAsText(), "public final class PlugWikiClient")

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

    @Test
    fun servesPluginJar() = testApplication {
        val dir = Files.createTempDirectory("plugwiki-jar")
        val jar = dir.resolve("PlugWiki-1.0.jar")
        Files.write(jar, byteArrayOf(0x50, 0x4B, 3, 4))
        val wiki = PlugWikiCore(
            WikiConfig(pagesDir = dir.resolve("pages"), apiKey = "k", publicUrl = "https://wiki.example.com", pluginJar = jar),
            NOPLogger.NOP_LOGGER,
        )
        application { wikiModule(wiki) }

        val res = client.get("/download/PlugWiki.jar")
        assertContains(res.headers[HttpHeaders.ContentDisposition]!!, "PlugWiki.jar")
        assertTrue(res.readRawBytes().contentEquals(byteArrayOf(0x50, 0x4B, 3, 4)))
        assertContains(client.get("/download/ai-guide.md").bodyAsText(), "`https://wiki.example.com/download/PlugWiki.jar`（この Wiki と同じ版）")
    }
}
