package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 編集画面とプレビューの許可、IP ごとの回数制限 */
class LimitTest {
    private fun wiki(perMinute: Int = 120, preview: Int = 60) = PlugWikiCore(
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-limit"), apiKey = "key", mcEmoji = false,
            rateLimitPerMinute = perMinute, previewLimitPerMinute = preview),
        NOPLogger.NOP_LOGGER,
    )

    @Test
    fun limiterRefillsOverTime() {
        var now = 0L
        val l = RateLimiter(3) { now }
        repeat(3) { assertTrue(l.tryAcquire("a")) }
        assertFalse(l.tryAcquire("a"), "4 回目は断る")
        assertTrue(l.tryAcquire("b"), "別の IP は数えない")
        now += 20_000_000_000L // 20 秒 → 1 回分たまる
        assertTrue(l.tryAcquire("a"))
        assertFalse(l.tryAcquire("a"))
        assertTrue(RateLimiter(0).let { z -> (1..1000).all { z.tryAcquire("a") } }, "0 なら制限しない")
    }

    @Test
    fun editorAndPreviewNeedLogin() = testApplication {
        val w = wiki()
        w.publishPage("P", "# P\nひみつの中身")
        application { wikiModule(w) }

        val noLogin = client.get("/edit/P")
        assertEquals(HttpStatusCode.Forbidden, noLogin.status)
        val body = noLogin.bodyAsText()
        assertContains(body, "編集するには、マイクラでの確認が要ります")
        assertFalse(body.contains("editor-text"))
        assertFalse(body.contains("ひみつの中身"), "元の本文も見せない")
        assertEquals(HttpStatusCode.Forbidden, client.get("/edit/P?rev=abc").status)
        assertEquals(HttpStatusCode.Forbidden, client.submitForm("/api/preview", parameters { append("text", "# x") }).status)

        val cookie = w.sessionCookie("Steve")
        assertContains(client.get("/edit/P") { header(HttpHeaders.Cookie, cookie) }.bodyAsText(), "editor-text")
        val preview = client.submitForm("/api/preview", parameters { append("text", "# 題") }) { header(HttpHeaders.Cookie, cookie) }
        assertEquals(HttpStatusCode.OK, preview.status)
        assertContains(preview.bodyAsText(), "題")
    }

    @Test
    fun pagesAreRateLimitedPerIp() = testApplication {
        val w = wiki(perMinute = 5)
        w.putPage("P", "# P")
        application { wikiModule(w) }
        repeat(5) { assertEquals(HttpStatusCode.OK, client.get("/pages/P").status) }
        val over = client.get("/pages/P")
        assertEquals(HttpStatusCode.TooManyRequests, over.status)
        assertEquals("60", over.headers[HttpHeaders.RetryAfter])
        assertContains(over.bodyAsText(), "アクセスが多すぎます")
        // CSS などの軽いファイルと、API キー付きのプラグインの通信は数えない
        assertEquals(HttpStatusCode.OK, client.get("/static/wiki.css").status)
        assertEquals(HttpStatusCode.OK, client.get("/api/pages/P") { header(HttpHeaders.Authorization, "Bearer key") }.status)
    }

    @Test
    fun previewIsRateLimited() = testApplication {
        val w = wiki(preview = 2)
        application { wikiModule(w) }
        val cookie = w.sessionCookie("Steve")
        repeat(2) {
            assertEquals(HttpStatusCode.OK, client.submitForm("/api/preview", parameters { append("text", "# x") }) { header(HttpHeaders.Cookie, cookie) }.status)
        }
        assertEquals(HttpStatusCode.TooManyRequests,
            client.submitForm("/api/preview", parameters { append("text", "# x") }) { header(HttpHeaders.Cookie, cookie) }.status)
    }
}
