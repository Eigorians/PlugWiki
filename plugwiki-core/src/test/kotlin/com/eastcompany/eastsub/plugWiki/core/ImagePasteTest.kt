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

/** ゲーム内のリンクで付ける編集の許可と、編集画面への画像のコピー＆ペースト */
class ImagePasteTest {
    private fun wiki() = PlugWikiCore(
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-paste").resolve("pages"), apiKey = "key", port = 8080, host = "127.0.0.1", mcEmoji = false),
        NOPLogger.NOP_LOGGER,
    )

    private fun png(): ByteArray = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB), "png", it) }.toByteArray()

    @Test
    fun tokenIsSingleUseAndExpires() {
        val a = EditAccess(sessionTtl = Duration.ofDays(7), tokenTtl = Duration.ofMinutes(10))
        val now = Instant.parse("2026-01-01T00:00:00Z")
        val t = a.issue("Steve", now)
        assertTrue(t.length >= 40)
        val (sid, s) = assertNotNull(a.redeem(t, now))
        assertEquals("Steve", s.player)
        assertNull(a.redeem(t, now)) // 2 回目は使えない
        assertNotNull(a.session(sid, now.plus(Duration.ofDays(6))))
        assertNull(a.session(sid, now.plus(Duration.ofDays(8))))
        assertEquals("7 日", a.sessionLabel)
        // 10 分過ぎたトークンは使えない
        val old = a.issue("Alex", now)
        assertNull(a.redeem(old, now.plus(Duration.ofMinutes(11))))
        // もう一度出したら、前のリンクは使えない
        val first = a.issue("Alex", now)
        a.issue("Alex", now)
        assertNull(a.redeem(first, now))
    }

    /** 許可は再起動しても続き、ファイルには許可の値そのものを書かない。管理者はプレイヤーごとにやめられる */
    @Test
    fun sessionsSurviveRestartAndCanBeRevoked() {
        val file = Files.createTempDirectory("plugwiki-sessions").resolve("sessions.json")
        val a = EditAccess(file = file)
        val (sid, _) = assertNotNull(a.redeem(a.issue("Troll")))
        val (other, _) = assertNotNull(a.redeem(a.issue("Steve")))
        val saved = Files.readString(file)
        assertFalse(saved.contains(sid), "許可の値はファイルに書かない")
        assertContains(saved, "Troll")

        val b = EditAccess(file = file) // 再起動
        assertEquals("Troll", b.session(sid)?.player)
        assertEquals(1, b.revokePlayer("troll"))
        assertNull(b.session(sid))
        assertNotNull(b.session(other), "ほかの人の許可は残る")
        assertNull(EditAccess(file = file).session(sid), "やめた許可は再起動しても戻らない")
        assertEquals(0, b.revokePlayer("Nobody"))
    }

    @Test
    fun pastedImagesLastADay() {
        val w = wiki()
        val now = Instant.now()
        val e = w.pasteImage(png(), "Steve", now)
        assertTrue(e.pasted)
        assertEquals(now.plus(Duration.ofDays(1)), e.until)
    }

    @Test
    fun pasteFlowOverHttp() = testApplication {
        val w = wiki()
        application { wikiModule(w) }
        val c = createClient { followRedirects = false }

        // 許可が無ければ貼れない・保存できない（書いた本文は消えない）
        assertEquals(HttpStatusCode.Forbidden, c.post("/api/paste") { header(HttpHeaders.ContentType, "image/png"); setBody(png()) }.status)
        // 許可が無ければ編集画面も開けない（案内だけ出す）
        val noLoginRes = c.get("/edit/テスト")
        assertEquals(HttpStatusCode.Forbidden, noLoginRes.status)
        val noLogin = noLoginRes.bodyAsText()
        assertContains(noLogin, "編集するには")
        assertContains(noLogin, "/wiki edit")
        assertFalse(noLogin.contains("editor-text"), "本文の入力欄は出さない")
        val refused = c.submitForm("/edit/テスト", parameters { append("text", "# テスト\n荒らし"); append("base", "new") }).bodyAsText()
        assertContains(refused, "保存するには")
        assertContains(refused, "荒らし")
        assertNull(w.getPage("テスト"))

        // ゲーム内のリンクを開くと、クッキーが付いてトークンの無い URL へ移る
        val link = assertNotNull(w.issueEditLink("Steve").url)
        val token = link.substringAfter(EditAccess.TOKEN_PREFIX)
        val opened = c.get(EditAccess.TOKEN_PREFIX + token)
        assertEquals(HttpStatusCode.Found, opened.status)
        assertEquals("/session", opened.headers[HttpHeaders.Location])
        assertEquals("no-referrer", opened.headers["Referrer-Policy"])
        val setCookie = assertNotNull(opened.headers[HttpHeaders.SetCookie])
        assertContains(setCookie, "HttpOnly")
        assertContains(setCookie, "Max-Age=604800") // 7 日
        val cookie = setCookie.substringBefore(';')
        // 同じリンクは 2 回使えない
        assertEquals(HttpStatusCode.Forbidden, c.get(EditAccess.TOKEN_PREFIX + token).status)

        assertContains(c.get("/session") { header(HttpHeaders.Cookie, cookie) }.bodyAsText(), "Steve")
        assertContains(c.get("/edit/テスト") { header(HttpHeaders.Cookie, cookie) }.bodyAsText(), "data-paste=\"1\"")

        // 画像でないもの・Content-Type が画像でないものは断る
        assertEquals(HttpStatusCode.BadRequest, c.post("/api/paste") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.ContentType, "image/png"); setBody("abc".toByteArray()) }.status)
        assertEquals(HttpStatusCode.UnsupportedMediaType, c.post("/api/paste") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.ContentType, "text/plain"); setBody(png()) }.status)

        val res = c.post("/api/paste") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.ContentType, "image/png"); setBody(png()) }
        assertEquals(HttpStatusCode.OK, res.status)
        val url = Json.parseToJsonElement(res.bodyAsText()).jsonObject["url"]!!.jsonPrimitive.content
        assertTrue(url.startsWith("/inbox/Steve/"))

        // 保存するまでは、許可のある人にしか見えない。一覧にも出さない
        assertEquals(HttpStatusCode.NotFound, c.get(url).status)
        assertEquals(HttpStatusCode.OK, c.get(url) { header(HttpHeaders.Cookie, cookie) }.status)
        val list = c.get("/api/inbox").bodyAsText()
        assertFalse(list.contains(url), list.take(400))

        // 保存すると、すぐページに反映され、画像はページのファイルになる
        val saved = c.submitForm("/edit/テスト", parameters { append("text", "# テスト\n\n![画像]($url)\n"); append("base", "new") }) {
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.Found, saved.status)
        assertEquals(PagePaths.urlPath("テスト"), saved.headers[HttpHeaders.Location])
        val page = assertNotNull(w.getPage("テスト"))
        assertContains(page, "/files/")
        assertFalse(page.contains("/inbox/"))
        assertEquals("Steve", w.meta("テスト")!!.history.last().by)

        // 許可をやめる
        c.post("/session/logout") { header(HttpHeaders.Cookie, cookie) }
        assertEquals(HttpStatusCode.Forbidden, c.post("/api/paste") { header(HttpHeaders.Cookie, cookie); header(HttpHeaders.ContentType, "image/png"); setBody(png()) }.status)
    }

    @Test
    fun relayAsksTheMainWikiForTheLinkAndLogout() = testApplication {
        val w = wiki()
        application { wikiModule(w) }
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/edit-link") { setBody("""{"by":"Steve"}""") }.status)
        val body = client.post("/api/edit-link") { header(HttpHeaders.Authorization, "Bearer key"); setBody("""{"by":"Steve"}""") }.bodyAsText()
        assertContains(body, "/token/")

        val cookie = w.sessionCookie("Troll")
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/logout") { setBody("""{"player":"Troll"}""") }.status)
        val out = client.post("/api/logout") { header(HttpHeaders.Authorization, "Bearer key"); setBody("""{"player":"Troll"}""") }.bodyAsText()
        assertContains(out, "1 件")
        assertNull(w.editAccess.session(cookie.substringAfter('=')))
    }
}
