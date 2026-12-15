package com.eastcompany.eastsub.plugWiki.core

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.contentCharset
import io.ktor.server.request.contentLength
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.security.MessageDigest

internal class WikiServer(private val wiki: PlugWikiCore) {
    private var engine: EmbeddedServer<*, *>? = null

    fun start() {
        val c = wiki.config
        engine = embeddedServer(CIO, port = c.port, host = c.host) { wikiModule(wiki) }.start(wait = false)
    }

    fun stop() {
        engine?.stop(gracePeriodMillis = 500, timeoutMillis = 2000)
        engine = null
    }
}

private const val MAX_BODY_BYTES = 1024 * 1024

/** ルーティング。テストからも使う。 */
internal fun Application.wikiModule(wiki: PlugWikiCore) {
    val css = DefaultPages.css()

    routing {
        get("/") { call.respondPage(wiki, PagePaths.INDEX) }

        get("/pages/{path...}") {
            val raw = call.parameters.getAll("path").orEmpty().joinToString("/")
            if (raw.isEmpty()) return@get call.respondRedirect("/")
            val path = PagePaths.normalize(raw) ?: return@get call.respondNotFound(wiki, raw)
            if (path == PagePaths.INDEX) return@get call.respondRedirect("/")
            call.respondPage(wiki, path)
        }

        get("/list") { call.respondPageList(wiki) }

        get(PagePaths.AI_GUIDE_DOWNLOAD) {
            val fileName = "${wiki.config.title}-AI指示書.md"
            val encoded = java.net.URLEncoder.encode(fileName, Charsets.UTF_8).replace("+", "%20")
            call.response.headers.append(
                HttpHeaders.ContentDisposition,
                "attachment; filename=\"plugwiki-ai-guide.md\"; filename*=UTF-8''$encoded",
            )
            call.respondText(wiki.aiGuide(), ContentType("text", "markdown").withCharset(Charsets.UTF_8))
        }

        get(PagePaths.CLIENT_DOWNLOAD) {
            val source = DefaultPages.clientSource() ?: return@get call.respond(HttpStatusCode.NotFound)
            call.response.headers.append(HttpHeaders.ContentDisposition, "attachment; filename=\"PlugWikiClient.java\"")
            call.respondText(source, ContentType("text", "x-java-source").withCharset(Charsets.UTF_8))
        }

        get(PagePaths.PLUGIN_JAR_DOWNLOAD) {
            val jar = wiki.pluginJar() ?: return@get call.respond(HttpStatusCode.NotFound)
            call.response.headers.append(HttpHeaders.ContentDisposition, "attachment; filename=\"PlugWiki.jar\"")
            call.respondBytes(java.nio.file.Files.readAllBytes(jar), ContentType("application", "java-archive"))
        }

        get(PagePaths.API_JAR_DOWNLOAD) {
            val jar = DefaultPages.apiJar() ?: return@get call.respond(HttpStatusCode.NotFound)
            call.response.headers.append(HttpHeaders.ContentDisposition, "attachment; filename=\"plugwiki-api.jar\"")
            call.respondBytes(jar, ContentType("application", "java-archive"))
        }

        // 画像の配信
        get("/files/{path...}") {
            val path = call.filePathOrNull(wiki) ?: return@get call.respond(HttpStatusCode.NotFound)
            val data = wiki.fileStore().read(path) ?: return@get call.respond(HttpStatusCode.NotFound)
            val type = FileStore.typeOf(path)!!
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            call.response.headers.append(HttpHeaders.CacheControl, "public, max-age=300")
            call.respondBytes(data, ContentType.parse(type.contentType))
        }

        // Minecraft の絵文字
        get("$EMOJI_PREFIX{file}") {
            val name = call.parameters["file"].orEmpty().removeSuffix(".png")
            val file = wiki.textures()?.file(name) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            call.response.headers.append(HttpHeaders.CacheControl, "public, max-age=3600")
            call.respondBytes(Files.readAllBytes(file), ContentType.Image.PNG)
        }

        get("/emoji") { call.respondEmojiList(wiki) }

        get("/static/wiki.css") { call.respondText(css, ContentType.Text.CSS.withCharset(Charsets.UTF_8)) }

        // ---- HTTP API ----
        // 使える絵文字の名前（AI やプログラムが確かめる用）
        get("/api/emoji") {
            val t = wiki.textures()
            val json = buildJsonObject {
                put("ready", t?.isReady == true)
                put("version", t?.resolvedVersion)
                putJsonArray("names") { t?.names()?.forEach { add(it) } }
            }
            call.respondText(json.toString(), ContentType.Application.Json)
        }

        route("/api/files") {
            get {
                val json = buildJsonArray {
                    wiki.fileStore().list().forEach { f ->
                        addJsonObject {
                            put("path", f.path)
                            put("size", f.size)
                            put("url", wiki.fileUrl(f.path))
                            put("markdown", "![](${PagePaths.fileUrlPath(f.path)})")
                        }
                    }
                }
                call.respondText(json.toString(), ContentType.Application.Json)
            }

            put("{path...}") {
                if (!call.authorized(wiki)) return@put call.respond(HttpStatusCode.Unauthorized)
                val path = call.filePathOrNull(wiki)
                    ?: return@put call.respond(HttpStatusCode.BadRequest, "使えないファイル名です（png / jpg / gif / webp だけ）")
                val max = wiki.config.maxFileMb.toLong() * 1024 * 1024
                if ((call.request.contentLength() ?: 0) > max) return@put call.respond(HttpStatusCode.PayloadTooLarge)
                val created = wiki.fileStore().read(path) == null
                try {
                    wiki.putFile(path, call.receive<ByteArray>())
                } catch (e: IllegalArgumentException) {
                    return@put call.respond(HttpStatusCode.BadRequest, e.message ?: "不正なファイルです")
                }
                call.response.headers.append(HttpHeaders.Location, wiki.fileUrl(path))
                call.respond(if (created) HttpStatusCode.Created else HttpStatusCode.NoContent)
            }

            delete("{path...}") {
                if (!call.authorized(wiki)) return@delete call.respond(HttpStatusCode.Unauthorized)
                val path = call.filePathOrNull(wiki) ?: return@delete call.respond(HttpStatusCode.BadRequest)
                call.respond(if (wiki.deleteFile(path)) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
            }
        }

        route("/api/pages") {
            get {
                val json = buildJsonArray {
                    wiki.listPages().sortedBy { it.path }.forEach { p ->
                        addJsonObject {
                            put("path", p.path)
                            put("title", p.title)
                            put("lastModified", p.lastModified.toString())
                            put("url", wiki.pageUrl(p.path))
                        }
                    }
                }
                call.respondText(json.toString(), ContentType.Application.Json)
            }

            get("{path...}") {
                val path = call.pagePathOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest, "不正なページ名です")
                val text = wiki.getPage(path) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respondText(text, ContentType("text", "markdown").withCharset(Charsets.UTF_8))
            }

            put("{path...}") {
                if (!call.authorized(wiki)) return@put call.respond(HttpStatusCode.Unauthorized)
                val path = call.pagePathOrNull() ?: return@put call.respond(HttpStatusCode.BadRequest, "不正なページ名です")
                val bytes = call.receive<ByteArray>()
                if (bytes.size > MAX_BODY_BYTES) return@put call.respond(HttpStatusCode.PayloadTooLarge)
                val created = !wiki.pageExists(path)
                wiki.putPage(path, bytes.toString(call.request.contentCharset() ?: Charsets.UTF_8))
                call.response.headers.append(HttpHeaders.Location, wiki.pageUrl(path))
                call.respond(if (created) HttpStatusCode.Created else HttpStatusCode.NoContent)
            }

            delete("{path...}") {
                if (!call.authorized(wiki)) return@delete call.respond(HttpStatusCode.Unauthorized)
                val path = call.pagePathOrNull() ?: return@delete call.respond(HttpStatusCode.BadRequest, "不正なページ名です")
                call.respond(if (wiki.deletePage(path)) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
            }
        }
    }
}

private fun ApplicationCall.filePathOrNull(wiki: PlugWikiCore): String? =
    wiki.fileStore().normalize(parameters.getAll("path").orEmpty().joinToString("/"))

private fun ApplicationCall.pagePathOrNull(): String? =
    PagePaths.normalize(parameters.getAll("path").orEmpty().joinToString("/"))

/** `Authorization: Bearer <api-key>` を確認する */
private fun ApplicationCall.authorized(wiki: PlugWikiCore): Boolean {
    val key = wiki.config.apiKey
    if (key.isBlank()) return false
    val given = request.header(HttpHeaders.Authorization)?.removePrefix("Bearer ")?.trim() ?: return false
    return MessageDigest.isEqual(given.toByteArray(), key.toByteArray())
}
