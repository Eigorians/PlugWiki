package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.helpers.NOPLogger
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 編集画面への画像のコピー＆ペースト（ゲーム内のリンクで許可した人だけ） */
class ImagePasteTest {
    private fun wiki() = PlugWikiCore(
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-paste").resolve("pages"), apiKey = "key", port = 8080, host = "127.0.0.1", mcEmoji = false),
        NOPLogger.NOP_LOGGER,
    )

    private fun png(): ByteArray = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB), "png", it) }.toByteArray()

    @Test
    fun tokenIsSingleUseAndExpires() {
        val a = ImageAccess(tokenTtl = Duration.ofMinutes(10), sessionTtl = Duration.ofHours(3))
        val now = Instant.parse("2026-01-01T00:00:00Z")
        val t = a.issue("Steve", now)
        assertTrue(t.length >= 40)
        val (sid, s) = assertNotNull(a.redeem(t, now))
        assertEquals("Steve", s.player)
        assertNull(a.redeem(t, now)) // 2 回目は使えない
        assertNotNull(a.session(sid, now.plus(Duration.ofHours(2))))
        assertNull(a.session(sid, now.plus(Duration.ofHours(4))))
        // 10 分過ぎたトークンは使えない
        val old = a.issue("Alex", now)
        assertNull(a.redeem(old, now.plus(Duration.ofMinutes(11))))
        // もう一度出したら、前のリンクは使えない
        val first = a.issue("Alex", now)
        a.issue("Alex", now)
        assertNull(a.redeem(first, now))
    }

    @Test
    fun pastedImagesExpireUnlessADraftKeepsThem() {
        val w = wiki()
        val now = Instant.now()
        val e = w.pasteImage(png(), "Steve", now)
        assertTrue(e.pasted)
        assertEquals(now.plus(Duration.ofMinutes(30)), e.until)
        w.keepInboxImages("![x](${e.url})", now.plus(Duration.ofMinutes(50)))
        assertNotNull(w.inbox().get(e.key, now.plus(Duration.ofMinutes(40))))
        assertNull(w.inbox().get(e.key, now.plus(Duration.ofMinutes(51))))
    }

    @Test
    fun pasteFlowOverHttp() = testApplication {
        val w = wiki()
        application { wikiModule(w) }
        val c = createClient { followRedirects = false }

        // 許可が無ければ貼れない
        assertEquals(HttpStatusCode.Forbidden, c.post("/api/paste") { header(HttpHeaders.ContentType, "image/png"); setBody(png()) }.status)
        assertContains(c.get("/edit/テスト").bodyAsText(), "data-paste=\"0\"")

        // ゲーム内のリンクを開くと、クッキーが付いてトークンの無い URL へ移る
        val link = assertNotNull(w.issueImageLink("Steve").url)
        val token = link.substringAfter(ImageAccess.TOKEN_PREFIX)
        val opened = c.get(ImageAccess.TOKEN_PREFIX + token)
        assertEquals(HttpStatusCode.Found, opened.status)
        assertEquals("/image-access", opened.headers[HttpHeaders.Location])
        assertEquals("no-referrer", opened.headers["Referrer-Policy"])
        val setCookie = assertNotNull(opened.headers[HttpHeaders.SetCookie])
        assertContains(setCookie, "HttpOnly")
        val cookie = setCookie.substringBefore(';')
        // 同じリンクは 2 回使えない
        assertEquals(HttpStatusCode.Forbidden, c.get(ImageAccess.TOKEN_PREFIX + token).status)

        assertContains(c.get("/image-access") { header(HttpHeaders.Cookie, cookie) }.bodyAsText(), "Steve")
        assertContains(c.get("/edit/テスト") { header(HttpHeaders.Cookie, cookie) }.bodyAsText(), "data-paste=\"1\"")

        // 画像でないもの・Content-Type が画像でないものは断る
        assertEquals(HttpStatusCode.BadRequest, c.post("/api/paste") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.ContentType, "image/png"); setBody("abc".toByteArray()) }.status)
        assertEquals(HttpStatusCode.UnsupportedMediaType, c.post("/api/paste") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.ContentType, "text/plain"); setBody(png()) }.status)

        val res = c.post("/api/paste") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.ContentType, "image/png"); setBody(png()) }
        assertEquals(HttpStatusCode.OK, res.status)
        val url = Json.parseToJsonElement(res.bodyAsText()).jsonObject["url"]!!.jsonPrimitive.content
        assertTrue(url.startsWith("/inbox/Steve/"))

        // 反映するまでは、許可のある人にしか見えない。一覧にも出さない
        assertEquals(HttpStatusCode.NotFound, c.get(url).status)
        assertEquals(HttpStatusCode.OK, c.get(url) { header(HttpHeaders.Cookie, cookie) }.status)
        val list = c.get("/api/inbox").bodyAsText()
        assertFalse(list.contains(url), list.take(400))

        // 下書きを保存して反映すると、ページのファイルになる
        val saved = c.submitForm("/edit/テスト", parameters { append("text", "# テスト\n\n![画像]($url)\n"); append("base", "new") }) {
            header(HttpHeaders.Cookie, cookie)
        }.bodyAsText()
        val code = Regex("""/plugwiki apply ([A-Z0-9]+)""").find(saved)!!.groupValues[1]
        val r = w.applyDraft(code, "Steve")
        assertTrue(r.ok, r.message)
        val page = assertNotNull(w.getPage("テスト"))
        assertContains(page, "/files/")
        assertFalse(page.contains("/inbox/"))

        // 許可をやめる
        c.post("/image-access/logout") { header(HttpHeaders.Cookie, cookie) }
        assertEquals(HttpStatusCode.Forbidden, c.post("/api/paste") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.ContentType, "image/png"); setBody(png()) }.status)
    }

    @Test
    fun relayAsksTheMainWikiForTheLink() = testApplication {
        val w = wiki()
        application { wikiModule(w) }
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/image-link") { setBody("""{"by":"Steve"}""") }.status)
        val body = client.post("/api/image-link") { header(HttpHeaders.Authorization, "Bearer key"); setBody("""{"by":"Steve"}""") }.bodyAsText()
        assertContains(body, "/token/")
    }
}
