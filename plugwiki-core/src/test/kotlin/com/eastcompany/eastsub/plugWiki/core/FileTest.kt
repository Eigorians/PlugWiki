package com.eastcompany.eastsub.plugWiki.core

import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FileTest {
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)

    private fun newWiki(): PlugWikiCore {
        val dir = Files.createTempDirectory("plugwiki-files")
        return PlugWikiCore(
            WikiConfig(pagesDir = dir.resolve("pages"), apiKey = "k", maxFileMb = 1),
            NOPLogger.NOP_LOGGER,
        )
    }

    @Test
    fun storeValidates() {
        val wiki = newWiki()
        wiki.putFile("サッカー/ball.png", png)
        assertEquals(listOf("サッカー/ball.png"), wiki.listFiles())
        assertEquals("http://localhost:8080/files/%E3%82%B5%E3%83%83%E3%82%AB%E3%83%BC/ball.png", wiki.fileUrl("サッカー/ball.png"))
        // 拡張子と中身が違う・SVG・階層を抜ける・大きすぎる
        assertFailsWith<IllegalArgumentException> { wiki.putFile("a.jpg", png) }
        assertFailsWith<IllegalArgumentException> { wiki.putFile("a.svg", "<svg/>".toByteArray()) }
        assertFailsWith<IllegalArgumentException> { wiki.putFile("../a.png", png) }
        assertFailsWith<IllegalArgumentException> { wiki.putFile("big.png", png + ByteArray(1024 * 1024)) }
        assertTrue(wiki.deleteFile("サッカー/ball.png"))
        assertEquals(emptyList(), wiki.listFiles())
    }

    @Test
    fun httpUploadServeAndEmbed() = testApplication {
        val wiki = newWiki()
        application { wikiModule(wiki) }

        assertEquals(HttpStatusCode.Unauthorized, client.put("/api/files/ball.png") { setBody(png) }.status)
        val up = client.put("/api/files/%E3%82%B5%E3%83%83%E3%82%AB%E3%83%BC/ball.png") {
            header(HttpHeaders.Authorization, "Bearer k"); contentType(ContentType.Image.PNG); setBody(png)
        }
        assertEquals(HttpStatusCode.Created, up.status)
        val bad = client.put("/api/files/x.png") { header(HttpHeaders.Authorization, "Bearer k"); setBody("not png") }
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        val svg = client.put("/api/files/x.svg") { header(HttpHeaders.Authorization, "Bearer k"); setBody("<svg/>") }
        assertEquals(HttpStatusCode.BadRequest, svg.status)

        val got = client.get("/files/%E3%82%B5%E3%83%83%E3%82%AB%E3%83%BC/ball.png")
        assertEquals(HttpStatusCode.OK, got.status)
        assertEquals("image/png", got.headers[HttpHeaders.ContentType])
        assertEquals("nosniff", got.headers["X-Content-Type-Options"])
        assertContentEquals(png, got.readRawBytes())
        assertEquals(HttpStatusCode.NotFound, client.get("/files/none.png").status)

        assertContains(client.get("/api/files").bodyAsText(), "\"path\":\"サッカー/ball.png\"")

        wiki.putPage("サッカー", "# サッカー\n\n![ボール](/files/サッカー/ball.png)")
        assertContains(client.get("/pages/%E3%82%B5%E3%83%83%E3%82%AB%E3%83%BC").bodyAsText(), "<img src=\"/files/")

        val del = client.delete("/api/files/%E3%82%B5%E3%83%83%E3%82%AB%E3%83%BC/ball.png") { header(HttpHeaders.Authorization, "Bearer k") }
        assertEquals(HttpStatusCode.NoContent, del.status)
    }
}
