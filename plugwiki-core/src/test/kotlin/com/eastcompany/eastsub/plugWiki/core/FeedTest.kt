package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FeedTest {
    private fun newWiki(): PlugWikiCore = PlugWikiCore(
        WikiConfig(
            pagesDir = Files.createTempDirectory("plugwiki-feed"),
            apiKey = "secret",
            publicUrl = "https://wiki.example",
        ),
        NOPLogger.NOP_LOGGER,
    )

    private fun writePage(wiki: PlugWikiCore, path: String, text: String, at: Instant) {
        val store = PageStore(wiki.config.pagesDir)
        store.write(path, text)
        val file = store.find(path)!!
        Files.setLastModifiedTime(file, FileTime.from(at))
    }

    @Test
    fun feedHasAtomMetadata() = testApplication {
        val wiki = newWiki()
        writePage(wiki, "hello", "# Hello\nbody", Instant.parse("2026-01-02T03:04:05Z"))
        application { wikiModule(wiki) }

        val res = client.get("/feed.xml")
        assertEquals(HttpStatusCode.OK, res.status)
        val type = res.contentType()
        assertEquals(ContentType("application", "atom+xml"), type?.withoutParameters())
        val header = res.headers[HttpHeaders.ContentType].orEmpty()
        assertContains(header, "application/atom+xml")
        assertContains(header.lowercase(), "charset=utf-8")
        val body = res.bodyAsText()
        assertContains(body, """xmlns="http://www.w3.org/2005/Atom"""")
        assertContains(body, """xml:lang="ja"""")
        assertContains(body, "<id>https://wiki.example/feed.xml</id>")
        assertContains(body, "<title>PlugWiki</title>")
        assertContains(body, """<link rel="self" type="application/atom+xml" href="https://wiki.example/feed.xml"/>""")
        assertContains(body, """<link rel="alternate" href="https://wiki.example/"/>""")
        assertContains(body, "<author><name>PlugWiki</name></author>")
        assertContains(body, "<updated>2026-01-02T03:04:05Z</updated>")
    }

    @Test
    fun entriesAreOrderedEscapedAndSkipSpecialPages() = testApplication {
        val wiki = newWiki()
        val t1 = Instant.parse("2026-01-01T00:00:00Z")
        val t2 = Instant.parse("2026-01-03T00:00:00Z")
        val t3 = Instant.parse("2026-01-04T00:00:00Z")
        writePage(wiki, "old", "# Old & <old>\nold body", t1)
        writePage(wiki, "ショップ/新しい ページ", "# 新しい & <tag>\nsummary & <tag> 'quote' \"dquote\"", t2)
        writePage(wiki, "_menu", "# MENU_SHOULD_NOT_APPEAR\nmenu", t3)
        writePage(wiki, "ショップ/_parts/部品", "# PART_SHOULD_NOT_APPEAR\npart", t3.plusSeconds(1))
        application { wikiModule(wiki) }

        val body = client.get("/feed.xml").bodyAsText()
        val newUrl = wiki.pageUrl("ショップ/新しい ページ")
        assertTrue(newUrl.startsWith("https://wiki.example/pages/"))
        assertContains(newUrl, "%20")
        assertContains(body, "<title>新しい &amp; &lt;tag&gt;</title>")
        assertContains(body, "summary &amp; &lt;tag&gt; &apos;quote&apos; &quot;dquote&quot;")
        assertContains(body, "<id>$newUrl</id>")
        assertContains(body, """<link rel="alternate" href="$newUrl"/>""")
        assertContains(body, "<updated>${DateTimeFormatter.ISO_INSTANT.format(t2)}</updated>")
        val newIndex = body.indexOf("<id>$newUrl</id>")
        val oldIndex = body.indexOf("<id>${wiki.pageUrl("old")}</id>")
        assertTrue(newIndex >= 0 && oldIndex >= 0 && newIndex < oldIndex)
        assertFalse(body.contains("MENU_SHOULD_NOT_APPEAR"))
        assertFalse(body.contains("PART_SHOULD_NOT_APPEAR"))
        assertFalse(body.contains("_menu"))
        assertFalse(body.contains("_parts"))
    }

    @Test
    fun summaryIsTruncatedAndEscaped() = testApplication {
        val wiki = newWiki()
        val text = "# 長い & <tag>\n\n" + "a&<>\"'b".repeat(400) + "\nTAIL_MARKER"
        writePage(wiki, "long", text, Instant.parse("2026-01-01T00:00:00Z"))
        application { wikiModule(wiki) }

        val body = client.get("/feed.xml").bodyAsText()
        assertContains(body, "a&amp;&lt;&gt;&quot;&apos;b")
        assertContains(body, "<summary type=\"text\">${Feed.escape(text.take(2000))}…</summary>")
        assertFalse(body.contains("TAIL_MARKER"))
    }

    @Test
    fun truncationDoesNotSplitSurrogatePair() {
        val text = "a".repeat(1999) + "😀" + "b".repeat(100)
        val out = Feed.truncate(text)
        assertEquals("a".repeat(1999) + "…", out)
        assertEquals(2000, out.length)
        assertFalse(out.contains("😀"))
    }

    @Test
    fun escapingStripsInvalidControlCharacters() {
        assertEquals("ab\t\n\rc", Feed.escape("a\u0000b\u0007\t\n\rc"))
    }

    @Test
    fun rss10AliasReturnsSameAtomFeed() = testApplication {
        val wiki = newWiki()
        writePage(wiki, "hello", "# Hello\nbody", Instant.parse("2026-01-02T03:04:05Z"))
        application { wikiModule(wiki) }

        val feed = client.get("/feed.xml")
        val rss = client.get("/rss10.xml")
        assertEquals(HttpStatusCode.OK, rss.status)
        assertEquals(ContentType("application", "atom+xml"), rss.contentType()?.withoutParameters())
        assertTrue(feed.bodyAsBytes().contentEquals(rss.bodyAsBytes()))
    }

    @Test
    fun editingChangesUpdatedButKeepsId() = testApplication {
        val wiki = newWiki()
        val t1 = Instant.parse("2026-01-01T00:00:00Z")
        val t2 = Instant.parse("2026-02-02T00:00:00Z")
        writePage(wiki, "page", "# Before\nold", t1)
        application { wikiModule(wiki) }

        val before = client.get("/feed.xml").bodyAsText()
        val id = "<id>${wiki.pageUrl("page")}</id>"
        assertContains(before, id)
        assertContains(before, "<updated>$t1</updated>")

        writePage(wiki, "page", "# After\nnew", t2)
        val after = client.get("/feed.xml").bodyAsText()
        assertContains(after, id)
        assertContains(after, "<updated>${DateTimeFormatter.ISO_INSTANT.format(t2)}</updated>")
        assertFalse(after.contains("<updated>${DateTimeFormatter.ISO_INSTANT.format(t1)}</updated>"))
    }

    @Test
    fun feedCapsAtFiftyNewestPages() = testApplication {
        val wiki = newWiki()
        val base = Instant.parse("2026-01-01T00:00:00Z")
        for (i in 0 until 55) {
            writePage(wiki, "p%02d".format(i), "# Page $i\nbody $i", base.plusSeconds(i.toLong()))
        }
        application { wikiModule(wiki) }

        val body = client.get("/feed.xml").bodyAsText()
        assertEquals(50, Regex("<entry>").findAll(body).count())
        assertFalse(body.contains("<id>${wiki.pageUrl("p00")}</id>"))
        assertFalse(body.contains("<id>${wiki.pageUrl("p04")}</id>"))
        assertContains(body, "<id>${wiki.pageUrl("p05")}</id>")
        assertContains(body, "<id>${wiki.pageUrl("p54")}</id>")
    }
}
