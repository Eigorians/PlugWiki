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
import kotlin.test.assertEquals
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
        // 前に作ったページの「指示書をダウンロード」も、案内文のページへ飛ぶ
        assertContains(page, "href=\"/ai\"")
        assertContains(page, "ai-button")
    }

    @Test
    fun bootstrapAndRawGuide() = testApplication {
        val dir = Files.createTempDirectory("plugwiki-boot")
        val wiki = PlugWikiCore(
            WikiConfig(pagesDir = dir, apiKey = "secret-key", title = "鯖", publicUrl = "https://wiki.example.com", mcEmoji = false),
            NOPLogger.NOP_LOGGER,
        )
        application { wikiModule(wiki) }

        // 全文はブラウザでそのまま読める（ダウンロードにならない）
        val raw = client.get("/ai-guide.md")
        assertTrue(raw.headers[HttpHeaders.ContentType]!!.startsWith("text/plain"))
        assertTrue(raw.headers[HttpHeaders.ContentDisposition] == null)
        assertEquals(wiki.aiGuide(), raw.bodyAsText())

        // 案内文は URL を指し、全文は入っていない
        val boot = wiki.aiBootstrap()
        assertContains(boot, "curl -s https://wiki.example.com/ai-guide.md")
        assertFalse(boot.contains("## 進め方"))

        // 取れないときは GitHub の共通版（開発版の jar は master、リリース版はタグ）
        val ref = if (DefaultPages.version.endsWith("SNAPSHOT")) "master" else "v${DefaultPages.version}"
        assertEquals(ref, DefaultPages.githubRef)
        assertContains(boot, "curl -s https://raw.githubusercontent.com/a-server-dev/PlugWiki/$ref/plugwiki-core/src/main/resources/plugwiki/ai-guide.md")
        assertTrue(boot.indexOf("/ai-guide.md") < boot.indexOf("raw.githubusercontent.com"), "Wiki が先、GitHub は控え")
        assertContains(client.get("/api/ai-guide/version").bodyAsText(), "\"githubUrl\":\"https://raw.githubusercontent.com/")
        // Wiki から配る指示書には、GitHub 用の読み替えの説明は入らない。ひな形（GitHub に置かれるもの）には入っている
        assertFalse(wiki.aiGuide().contains("github-only"))
        assertFalse(wiki.aiGuide().contains("GitHub に置いた共通版"))
        assertContains(DefaultPages.aiGuideTemplate(), "GitHub に置いた共通版")
        // ひな形の中で GitHub の共通版を読む人のために、{{WIKI_URL}} がそのまま残っていること
        assertContains(DefaultPages.aiGuideTemplate(), "{{WIKI_URL}}/ai-guide.md")
        // 独自の指示書（_aiguide）を使っている Wiki では、GitHub の共通版を勧めない
        wiki.putPage("_aiguide", "# 独自\n{{WIKI_URL}}")
        assertFalse(wiki.aiBootstrap().contains("github"))
        wiki.deletePage("_aiguide")

        // ダウンロードは案内文＋取得できないとき用の現在版
        val bundle = client.get("/download/ai-guide.md").bodyAsText()
        assertTrue(bundle.startsWith("# 鯖 連携ガイド（AI 向け）の読み方"))
        assertContains(bundle, "curl -s https://wiki.example.com/ai-guide.md")
        assertContains(bundle, "版 ${wiki.aiGuideVersion()}")
        assertTrue(bundle.indexOf("ここから現在版") < bundle.indexOf("## 進め方"))
        assertFalse(bundle.contains("secret-key"))

        // コピー用のページ
        val ai = client.get("/ai").bodyAsText()
        assertContains(ai, "id=\"ai-bootstrap\"")
        assertContains(ai, "curl -s https://wiki.example.com/ai-guide.md")
        assertContains(ai, "href=\"/download/ai-guide.md\"")
        assertContains(ai, "href=\"/ai-guide.md\"")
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

    @Test
    fun guideVersion() = testApplication {
        val dir = Files.createTempDirectory("plugwiki-guide-ver")
        val wiki = PlugWikiCore(
            WikiConfig(pagesDir = dir, apiKey = "secret-key", publicUrl = "https://wiki.example.com", mcEmoji = false),
            NOPLogger.NOP_LOGGER,
        )
        application { wikiModule(wiki) }

        val v = wiki.aiGuideVersion()
        assertTrue(Regex("[0-9a-f]{8}").matches(v), v)
        val json = client.get("/api/ai-guide/version").bodyAsText()
        assertContains(json, "\"guide\":\"$v\"")
        assertContains(json, "\"client\":\"${wiki.clientVersion()}\"")
        assertContains(json, "https://wiki.example.com/ai-guide.md")
        assertFalse(json.contains("secret-key"))

        val body = client.get("/download/ai-guide.md").bodyAsText()
        assertContains(body, "指示書の版: `$v`")
        assertContains(body, "https://wiki.example.com/api/ai-guide/version")

        // ページが増えても版は変わらない。指示書（_aiguide）を書き換えると変わる
        wiki.putPage("増えた", "# 増えた")
        kotlin.test.assertEquals(v, wiki.aiGuideVersion())
        wiki.putPage("_aiguide", "# 自前の指示書 {{GUIDE_VERSION}}")
        assertTrue(v != wiki.aiGuideVersion())
    }
}
