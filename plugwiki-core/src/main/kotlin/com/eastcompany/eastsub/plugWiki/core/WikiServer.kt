package com.eastcompany.eastsub.plugWiki.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.install
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.utils.io.writeFully
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.contentCharset
import io.ktor.server.request.contentLength
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.request.receiveParameters
import io.ktor.server.request.receiveText
import io.ktor.server.plugins.origin
import io.ktor.server.routing.post
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    val editorJs = DefaultPages.static("editor.js")
    val inventoryJs = DefaultPages.static("inventory.js")
    val codemirrorJs = DefaultPages.static("codemirror.js")
    val pageLimit = RateLimiter(wiki.config.rateLimitPerMinute)
    val previewLimit = RateLimiter(wiki.config.previewLimitPerMinute)
    val downloadLimit = RateLimiter(wiki.config.downloadLimitPerMinute)
    val tokenUses = TokenUses()
    // 画面のページは中で何度も読み込むので、ページより多めに許す
    val appLimit = RateLimiter(wiki.config.rateLimitPerMinute * 5)

    install(io.ktor.server.websocket.WebSockets) {
        pingPeriod = kotlin.time.Duration.parse("20s")
        timeout = kotlin.time.Duration.parse("60s")
        maxFrameSize = 32L * 1024 * 1024
    }

    // IP ごとの回数制限。画像・CSS・JS と、API キー付きのプラグインからの通信は数えない
    intercept(ApplicationCallPipeline.Plugins) {
        val c = context
        val path = c.request.path()
        if (RATE_FREE_PREFIXES.any { path.startsWith(it) } || c.authorized(wiki)) return@intercept
        if (!pageLimit.tryAcquire(c.clientIp())) {
            c.respondTooMany()
            finish()
        }
    }

    routing {
        appRoutes(wiki, appLimit)

        get("/") { call.respondPage(wiki, PagePaths.INDEX) }

        get("/pages/{path...}") {
            val raw = call.parameters.getAll("path").orEmpty().joinToString("/")
            if (raw.isEmpty()) return@get call.respondRedirect("/")
            val path = PagePaths.normalize(raw) ?: return@get call.respondNotFound(wiki, raw)
            if (path == PagePaths.INDEX) return@get call.respondRedirect("/")
            call.respondPage(wiki, path)
        }

        get("/list") { call.respondPageList(wiki) }

        // ---- 編集（ゲーム内の /plugwiki login のリンクで許可を受けたブラウザーだけが保存できる） ----
        get("/edit/{path...}") {
            val path = call.pagePathOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest, "不正なページ名です")
            // 編集画面は、ゲーム内の /wiki login のリンクで許可を受けたブラウザーにだけ見せる
            if (wiki.notEditableReason(path) == null && call.editSession(wiki) == null) {
                return@get call.respondEditor(wiki, path, loginOnly = true)
            }
            // 編集記録の「この版に戻す」から来たら、その版の本文を入れて開く
            val rev = call.request.queryParameters["rev"]
            if (rev != null) {
                val text = wiki.revision(path, rev) ?: return@get call.respondEditor(wiki, path, error = "その版は見つかりません（古くなって消えたか、番号の間違い）")
                return@get call.respondEditor(
                    wiki, path, text,
                    notice = "前の版 ${revisionLabel(wiki, path, rev)} の本文を読み込みました。保存すると、この版に戻ります",
                )
            }
            call.respondEditor(wiki, path)
        }

        post("/edit/{path...}") {
            if (!previewLimit.tryAcquire(call.clientIp())) return@post call.respondTooMany()
            val path = call.pagePathOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest, "不正なページ名です")
            if (wiki.notEditableReason(path) != null) return@post call.respondEditor(wiki, path)
            if ((call.request.contentLength() ?: 0) > MAX_BODY_BYTES * 2) return@post call.respond(HttpStatusCode.PayloadTooLarge)
            val form = call.receiveParameters()
            val text = form["text"].orEmpty().replace("\r\n", "\n")
            if (text.isBlank()) return@post call.respondEditor(wiki, path, text, "本文が空です")
            if (text.toByteArray().size > MAX_BODY_BYTES) return@post call.respondEditor(wiki, path, text, "本文が長すぎます")
            val base = form["base"]?.takeUnless { it == "new" }
            // 編集できるのは、ゲーム内の /plugwiki login のリンクで許可を受けたブラウザーだけ（荒らし対策。名前が残る）
            val session = call.editSession(wiki)
                ?: return@post call.respondEditor(wiki, path, text, "保存するには、マイクラで /wiki login を実行して、チャットに出たリンクを開いてください（書いた本文は残っています）")
            wiki.missingInboxImage(text)?.let { key ->
                return@post call.respondEditor(wiki, path, text, "一時画像「$key」が見つかりません（期限切れで消えたか、名前の間違い）。貼り直してください")
            }
            val r = wiki.saveEdit(path, text, base, session.player)
            if (!r.ok) return@post call.respondEditor(wiki, path, text, r.message)
            call.respondRedirect(PagePaths.urlPath(path))
        }

        // ゲーム内の /plugwiki login で出したリンク。トークンを使い切り、このブラウザーに編集の許可を渡す
        get("${EditAccess.TOKEN_PREFIX}{token}") {
            call.response.headers.append("Referrer-Policy", "no-referrer")
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            val r = wiki.editAccess.redeem(call.parameters["token"].orEmpty())
                ?: return@get call.respondEditAccess(wiki, null, "このリンクは使えません（使用済みか、期限切れです）。マイクラでもう一度 /wiki login を実行してください")
            val secure = if (wiki.config.baseUrl.startsWith("https://")) "; Secure" else ""
            call.response.headers.append(
                HttpHeaders.SetCookie,
                "${EditAccess.COOKIE}=${r.first}; Path=/; Max-Age=${wiki.editAccess.sessionTtl.seconds}; HttpOnly; SameSite=Lax$secure",
            )
            // トークンの入った URL を履歴に残さないよう、すぐ別の URL へ移す
            call.respondRedirect("/session")
        }

        get("/session") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            call.respondEditAccess(wiki, call.editSession(wiki), null)
        }

        // このブラウザーの編集の許可をやめる（共用の PC など）。上のバーのボタンからなら、元のページに戻す
        post("/session/logout") {
            wiki.editAccess.revoke(call.request.cookies[EditAccess.COOKIE])
            call.response.headers.append(HttpHeaders.SetCookie, "${EditAccess.COOKIE}=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax")
            val back = runCatching { call.receiveParameters()["back"] }.getOrNull()
            call.respondRedirect(back?.takeIf { safeBack(it) } ?: "/session")
        }

        // 新しいページ：名前を入れると、そのページの編集画面へ
        get("/new") {
            val q = call.request.queryParameters
            val raw = q["name"]
            if (raw == null) {
                val parent = q["parent"]?.let(PagePaths::normalize)?.takeUnless { PagePaths.isSpecial(it) }
                return@get call.respondNewPage(wiki, parent?.let { "$it/" }.orEmpty())
            }
            val path = PagePaths.normalize(raw)
                ?: return@get call.respondNewPage(wiki, raw, "この名前は使えません（空の階層・使えない文字・200 文字より長い、など）")
            if (PagePaths.isSpecial(path)) return@get call.respondNewPage(wiki, raw, "「_」で始まる名前は特別なページなので、Web からは作れません")
            if (path == PagePaths.INDEX || wiki.pageExists(path)) return@get call.respondNewPage(wiki, raw, "「$path」はもうあります。", existing = path)
            call.respondRedirect(editUrl(path))
        }

        // 編集画面に貼った画像を一時置き場に入れる（許可のある人だけ）
        post("/api/paste") {
            val s = call.editSession(wiki)
                ?: return@post call.respond(HttpStatusCode.Forbidden, "画像を貼るには、マイクラで /wiki login を実行して、出てきたリンクを開いてください")
            // ほかのサイトから送らせない（画像の Content-Type はブラウザーが事前に確かめるので、ほかのサイトからは送れない）
            if (call.request.header(HttpHeaders.ContentType)?.startsWith("image/") != true) return@post call.respond(HttpStatusCode.UnsupportedMediaType)
            val max = wiki.config.maxFileMb.toLong() * 1024 * 1024
            if ((call.request.contentLength() ?: 0) > max) return@post call.respond(HttpStatusCode.PayloadTooLarge, "画像が大きすぎます（上限 ${wiki.config.maxFileMb} MB）")
            val data = call.receive<ByteArray>()
            val e = try {
                wiki.pasteImage(data, s.player)
            } catch (e: IllegalArgumentException) {
                return@post call.respond(HttpStatusCode.BadRequest, e.message ?: "画像を入れられませんでした")
            }
            val json = buildJsonObject {
                put("name", e.name)
                put("url", e.url)
            }
            call.respondText(json.toString(), ContentType.Application.Json)
        }

        // 中継モードのサーバーの /plugwiki login。Web で編集する許可のリンクを作る
        post("/api/edit-link") {
            if (!call.authorized(wiki)) return@post call.respond(HttpStatusCode.Unauthorized)
            val body = runCatching { Json.parseToJsonElement(call.receiveText()).jsonObject }.getOrNull()
            val by = body?.get("by")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                ?: return@post call.respond(HttpStatusCode.BadRequest, "by がありません")
            // 古い中継は admin と uuid を送らない（管理者ではないとして扱う）
            val admin = body["admin"]?.jsonPrimitive?.content == "true"
            val uuid = body["uuid"]?.jsonPrimitive?.content?.let { runCatching { java.util.UUID.fromString(it) }.getOrNull() }
            val r = wiki.issueEditLink(by, admin, uuid)
            val json = buildJsonObject {
                put("ok", r.ok)
                put("message", r.message)
                r.url?.let { put("url", it) }
            }
            call.respondText(json.toString(), ContentType.Application.Json)
        }

        // 中継モードのサーバーの /plugwiki logout <プレイヤー>。その人の編集の許可を全部やめる
        post("/api/logout") {
            if (!call.authorized(wiki)) return@post call.respond(HttpStatusCode.Unauthorized)
            val player = runCatching { Json.parseToJsonElement(call.receiveText()).jsonObject["player"]!!.jsonPrimitive.content }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: return@post call.respond(HttpStatusCode.BadRequest, "player がありません")
            val r = wiki.logoutPlayer(player)
            val json = buildJsonObject {
                put("ok", r.ok)
                put("message", r.message)
                r.url?.let { put("url", it) }
            }
            call.respondText(json.toString(), ContentType.Application.Json)
        }

        get("/history/{path...}") {
            val path = call.pagePathOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest, "不正なページ名です")
            val rev = call.request.queryParameters["rev"]
            if (rev != null) return@get call.respondRevision(wiki, path, rev)
            call.respondHistory(wiki, path)
        }

        get(PagePaths.AI_GUIDE_DOWNLOAD) {
            val fileName = "${wiki.config.title}-AI指示書.md"
            val encoded = java.net.URLEncoder.encode(fileName, Charsets.UTF_8).replace("+", "%20")
            call.response.headers.append(
                HttpHeaders.ContentDisposition,
                "attachment; filename=\"plugwiki-ai-guide.md\"; filename*=UTF-8''$encoded",
            )
            call.respondText(wiki.aiGuideBundle(), ContentType("text", "markdown").withCharset(Charsets.UTF_8))
        }

        // 指示書の全文。ブラウザでもそのまま読めるよう text/plain で返す（AI は curl でここから取る）
        get(PagePaths.AI_GUIDE_RAW) {
            call.response.headers.append(HttpHeaders.CacheControl, "no-cache")
            call.respondText(wiki.aiGuide(), ContentType.Text.Plain.withCharset(Charsets.UTF_8))
        }

        get(PagePaths.AI_PAGE) { call.respondAiPage(wiki) }

        get(PagePaths.AI_GUIDE_VERSION) {
            val json = buildJsonObject {
                put("guide", wiki.aiGuideVersion())
                put("client", wiki.clientVersion())
                put("guideUrl", wiki.config.baseUrl + PagePaths.AI_GUIDE_RAW)
                put("clientUrl", wiki.config.baseUrl + PagePaths.CLIENT_DOWNLOAD)
                put("version", DefaultPages.version)
                wiki.githubGuideUrl()?.let { put("githubUrl", it) }
            }
            call.respondText(json.toString(), ContentType.Application.Json)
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

        // 編集画面で貼った一時画像（保存するまで、編集画面とプレビューで使う）
        get("${ImageInbox.PREFIX}{key...}") {
            val key = call.parameters.getAll("key").orEmpty().joinToString("/")
            val e = wiki.inbox().get(key) ?: return@get call.respond(HttpStatusCode.NotFound)
            // 貼った画像は、反映されるまで許可のある人にしか見せない（画像置き場として使われないように）
            if (e.pasted && call.editSession(wiki) == null) return@get call.respond(HttpStatusCode.NotFound)
            val data = wiki.inbox().read(e) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            call.response.headers.append(HttpHeaders.CacheControl, "no-cache")
            call.respondBytes(data, ContentType.parse(FileStore.typeOf(e.fileName)!!.contentType))
        }

        // 部品の一覧（編集画面の「部品を入れる」で使う）。?path= のページで使っているかも返す
        get("/api/parts") {
            val path = call.request.queryParameters["path"]?.let(PagePaths::normalize)
            val json = buildJsonArray {
                wiki.listParts(path).forEach { p ->
                    addJsonObject {
                        put("path", p.path)
                        put("group", p.group)
                        put("name", p.name)
                        put("ref", p.ref)
                        p.summary?.let { put("summary", it) }
                        put("used", p.used)
                        putJsonArray("usedIn") { p.usedIn.forEach { add(it) } }
                    }
                }
            }
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            call.respondText(json.toString(), ContentType.Application.Json)
        }

        // ---- 配布する zip ----

        // ダウンロード（IP ごとに回数を制限する。回線を埋められないように）
        get("${DownloadStore.PREFIX}{name...}") {
            val name = call.parameters.getAll("name").orEmpty().joinToString("/")
            val file = wiki.downloadStore().file(name) ?: return@get call.respond(HttpStatusCode.NotFound)
            // 一時的な URL か確かめる（期限・回数・署名）
            val token = call.request.queryParameters[DownloadToken.PARAM]
            var player: java.util.UUID? = null
            if (token != null || wiki.config.downloadRequireToken) {
                if (token == null) return@get call.respond(HttpStatusCode.Forbidden, "この zip は、サーバーに入ったときに配られる URL でしか落とせません")
                when (val c = DownloadToken.check(wiki.config.apiKey, name, token)) {
                    is DownloadToken.Check.Bad -> {
                        wiki.log.info("ダウンロードを断りました（{}）: {} {}", c.reason, name, call.clientIp())
                        return@get call.respond(HttpStatusCode.Forbidden, c.reason)
                    }
                    is DownloadToken.Check.Ok -> {
                        if (!tokenUses.tryUse(c)) {
                            wiki.log.info("ダウンロードを断りました（回数を使い切った URL）: {} プレイヤー {}", name, c.player ?: "-")
                            return@get call.respond(HttpStatusCode.Forbidden, "この URL は、決められた回数を使い切りました")
                        }
                        player = c.player
                    }
                }
            }
            // 同じ IP が同じ zip を続けて落とすのを止める（ほかの zip は別に数える）
            if (!downloadLimit.tryAcquire(call.clientIp() + "|" + name)) return@get call.respondTooMany()
            val entry = wiki.downloadStore().get(name)
            // GitHub に今の版があれば、そこへ送る（この Wiki の回線を使わない）。
            // ただし Wiki が http:// のときは、マイクラ（Java の HttpURLConnection）は https:// への転送をたどれないので、ここから配る
            if (entry != null && !(wiki.config.baseUrl.startsWith("http://") && call.fromMinecraft())) {
                val to = withContext(Dispatchers.IO) { wiki.githubRedirect(name, entry.sha1) }
                if (to != null) {
                    // 転送した時点で「落とした」と知らせる（最後まで落とせたかは、GitHub からはわからない）
                    player?.let { wiki.recordDownload(name, it, entry.sha1, true, entry.size) }
                    call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                    return@get call.respondRedirect(to, permanent = false)
                }
            }
            entry?.let { call.response.headers.append(HttpHeaders.ETag, "\"${it.sha1}\"") }
            call.response.headers.append(HttpHeaders.ContentDisposition, "attachment; filename=\"${name.substringAfterLast('/')}\"")
            call.response.headers.append(HttpHeaders.CacheControl, "no-cache")
            if (player == null || entry == null) return@get call.respond(io.ktor.server.http.content.LocalPathContent(file, ContentType.Application.Zip))
            // プレイヤーの URL なら、送り終えた（切れた）ことを記録して、プラグインに知らせる
            call.respond(TrackedFileContent(file) { completed, bytes -> wiki.recordDownload(name, player, entry.sha1, completed, bytes) })
        }

        // 独立サーバーの管理（中継モードのサーバーの /plugwiki remote ... から）
        route("/api/admin") {
            get("status") {
                if (!call.authorized(wiki)) return@get call.respond(HttpStatusCode.Unauthorized)
                call.respondAdmin(wiki, "status")
            }
            post("{action}") {
                if (!call.authorized(wiki)) return@post call.respond(HttpStatusCode.Unauthorized)
                val action = call.parameters["action"].orEmpty()
                if (action == "status" || action !in RemoteAdmin.ACTIONS) return@post call.respond(HttpStatusCode.NotFound)
                call.respondAdmin(wiki, action)
            }
        }

        // 中継モードのサーバーから、プラグインの zip を受け取る
        route("/api/downloads") {
            // 中継モードのサーバーが、自分の zip が落とされた知らせを取りに来る
            get("events") {
                if (!call.authorized(wiki)) return@get call.respond(HttpStatusCode.Unauthorized)
                val server = call.request.queryParameters["server"].orEmpty()
                val after = call.request.queryParameters["after"]?.toLongOrNull() ?: 0
                val (next, list) = wiki.downloadEvents.since(server, after)
                val json = buildJsonObject {
                    put("epoch", wiki.downloadEvents.epoch)
                    put("next", next)
                    put("events", buildJsonArray {
                        for (en in list) addJsonObject {
                            val e = en.event
                            put("server", e.server)
                            put("name", e.name)
                            put("player", e.player.toString())
                            put("sha1", e.sha1)
                            put("completed", e.completed)
                            put("bytes", e.bytes)
                            put("at", e.at.toString())
                        }
                    })
                }
                call.respondText(json.toString(), ContentType.Application.Json)
            }
            // 中継モードのサーバーの /plugwiki downloads：GitHub の状態
            get("github") {
                if (!call.authorized(wiki)) return@get call.respond(HttpStatusCode.Unauthorized)
                val json = buildJsonObject {
                    put("summary", wiki.githubSummary())
                    put("states", buildJsonObject {
                        for (d in wiki.listDownloads()) {
                            val full = d.server + "/" + d.name
                            wiki.githubState(full, d.sha1)?.let { put(full, it.label) }
                        }
                    })
                }
                call.respondText(json.toString(), ContentType.Application.Json)
            }
            // 中継モードのサーバーの /plugwiki downloads sync
            post("github/sync") {
                if (!call.authorized(wiki)) return@post call.respond(HttpStatusCode.Unauthorized)
                val lines = withContext(Dispatchers.IO) { wiki.githubSync() }
                call.respondText(buildJsonObject { put("lines", buildJsonArray { lines.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }) }.toString(), ContentType.Application.Json)
            }
            get {
                if (!call.authorized(wiki)) return@get call.respond(HttpStatusCode.Unauthorized)
                val json = buildJsonArray { wiki.listDownloads().forEach { add(downloadJson(it)) } }
                call.respondText(json.toString(), ContentType.Application.Json)
            }
            put("{name...}") {
                if (!call.authorized(wiki)) return@put call.respond(HttpStatusCode.Unauthorized)
                val name = call.parameters.getAll("name").orEmpty().joinToString("/")
                if (!DownloadStore.validName(name)) return@put call.respond(HttpStatusCode.BadRequest, DownloadStore.NAME_RULE + "（URL は /api/downloads/<サーバー ID>/<プラグイン名>/<ファイル名>.zip）")
                val max = wiki.config.maxDownloadMb.toLong() * 1024 * 1024
                if ((call.request.contentLength() ?: 0) > max) return@put call.respond(HttpStatusCode.PayloadTooLarge, "大きすぎます（上限 ${wiki.config.maxDownloadMb}MB）")
                val created = wiki.downloadStore().file(name) == null
                val instance = call.request.header(RelayWiki.INSTANCE_HEADER)
                val info = try {
                    withContext(Dispatchers.IO) {
                        call.receiveChannel().toInputStream().use { wiki.putDownloadFrom(name, it, instance) }
                    }
                } catch (e: IllegalArgumentException) {
                    return@put call.respond(HttpStatusCode.BadRequest, e.message ?: "不正な zip です")
                }
                call.respondText(downloadJson(info).toString(), ContentType.Application.Json, if (created) HttpStatusCode.Created else HttpStatusCode.OK)
            }
            delete("{name...}") {
                if (!call.authorized(wiki)) return@delete call.respond(HttpStatusCode.Unauthorized)
                val name = call.parameters.getAll("name").orEmpty().joinToString("/")
                call.respond(if (DownloadStore.validName(name) && wiki.deleteDownloadFull(name)) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
            }
        }

        // 編集画面のプレビュー（保存はしない）
        post("/api/preview") {
            // 誰でも重い描画をさせられないよう、編集の許可があるブラウザーだけ
            if (call.editSession(wiki) == null) return@post call.respond(HttpStatusCode.Forbidden, "プレビューは、マイクラで /wiki login を実行してから使えます")
            if (!previewLimit.tryAcquire(call.clientIp())) return@post call.respondTooMany()
            if ((call.request.contentLength() ?: 0) > MAX_BODY_BYTES * 2) return@post call.respond(HttpStatusCode.PayloadTooLarge)
            val form = call.receiveParameters()
            val text = form["text"].orEmpty().replace("\r\n", "\n")
            if (text.toByteArray().size > MAX_BODY_BYTES) return@post call.respond(HttpStatusCode.PayloadTooLarge)
            val r = wiki.rendering { wiki.renderText(text, form["path"]?.let(PagePaths::normalize), lineMarks = true) }
            val titleLine = r.titleLine?.let { " data-line=\"$it\"" }.orEmpty()
            val html = (r.title?.let { "<h1 class=\"page-name\"$titleLine>" + escapeHtml(it) + "</h1>" } ?: "") + r.html
            call.respondText(html, ContentType.Text.Html.withCharset(Charsets.UTF_8))
        }

        // Minecraft の絵文字（名前に . があればリソースパックのアイテム）
        get("$EMOJI_PREFIX{file}") {
            val name = call.parameters["file"].orEmpty().removeSuffix(".png")
            val file = if ('.' in name) {
                // 初めてなら描くので、別のスレッドで（2 回目からは保存した絵を返すだけ）
                wiki.packEmoji()?.let { p -> withContext(Dispatchers.IO) { p.file(name) } }
            } else {
                wiki.textures()?.file(name)
            } ?: return@get call.respond(HttpStatusCode.NotFound)
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            if ('.' in name) {
                // リソースパックは差し替えられるので、ブラウザには毎回確かめさせる（変わっていなければ 304 で中身は送らない）
                val etag = "\"${file.parent.fileName}\""
                call.response.headers.append(HttpHeaders.ETag, etag)
                call.response.headers.append(HttpHeaders.CacheControl, "no-cache")
                if (call.request.headers[HttpHeaders.IfNoneMatch] == etag) return@get call.respond(HttpStatusCode.NotModified)
            } else {
                call.response.headers.append(HttpHeaders.CacheControl, "public, max-age=3600")
            }
            call.respondBytes(Files.readAllBytes(file), ContentType.Image.PNG)
        }

        get("/emoji") { call.respondEmojiList(wiki) }
        // 自動で作る一覧ページの短い URL
        get("/commands") { call.respondRedirect(PagePaths.urlPath(CommandList.PAGE)) }
        get("/recipes") { call.respondRedirect(PagePaths.urlPath(PagePaths.RECIPES)) }

        get("/static/wiki.css") { call.respondText(css, ContentType.Text.CSS.withCharset(Charsets.UTF_8)) }
        get("/static/editor.js") { call.respondText(editorJs, ContentType.Text.JavaScript.withCharset(Charsets.UTF_8)) }
        get("/static/codemirror.js") { call.respondText(codemirrorJs, ContentType.Text.JavaScript.withCharset(Charsets.UTF_8)) }
        get("/static/inventory.js") { call.respondText(inventoryJs, ContentType.Text.JavaScript.withCharset(Charsets.UTF_8)) }

        // ---- HTTP API ----
        // 使える絵文字の名前（AI やプログラムが確かめる用）
        get("/api/emoji") {
            val t = wiki.textures()
            val p = wiki.packEmoji()
            val json = buildJsonObject {
                put("ready", t?.isReady == true)
                put("version", t?.resolvedVersion)
                putJsonArray("names") { t?.names()?.forEach { add(it) } }
                // リソースパックのアイテム（:名前空間.ID:）
                put("packsReady", p?.isReady == true)
                putJsonArray("packNames") { p?.names()?.forEach { add(it) } }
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
                val written = try {
                    wiki.putFile(path, call.receive<ByteArray>(), call.pluginWriter())
                } catch (e: IllegalArgumentException) {
                    return@put call.respond(HttpStatusCode.BadRequest, e.message ?: "不正なファイルです")
                }
                call.response.headers.append(HttpHeaders.Location, wiki.fileUrl(path))
                call.respond(if (!written) HttpStatusCode.Accepted else if (created) HttpStatusCode.Created else HttpStatusCode.NoContent)
            }

            delete("{path...}") {
                if (!call.authorized(wiki)) return@delete call.respond(HttpStatusCode.Unauthorized)
                val path = call.filePathOrNull(wiki) ?: return@delete call.respond(HttpStatusCode.BadRequest)
                call.respond(if (wiki.deleteFile(path, call.pluginWriter())) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
            }
        }

        // 荒らしの編集をまとめて戻す（中継モードのサーバーから、管理者のコマンドで呼ばれる）
        post("/api/revert") {
            if (!call.authorized(wiki)) return@post call.respond(HttpStatusCode.Unauthorized)
            val o = runCatching { Json.parseToJsonElement(call.receiveText()).jsonObject }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest)
            val player = o["player"]?.jsonPrimitive?.content.orEmpty()
            val hours = o["hours"]?.jsonPrimitive?.content?.toLongOrNull() ?: 24
            val by = o["by"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return@post call.respond(HttpStatusCode.BadRequest, "by がありません")
            val apply = o["apply"]?.jsonPrimitive?.content?.toBoolean() ?: false
            val r = wiki.revertPlayer(player, java.time.Instant.now().minus(java.time.Duration.ofHours(hours.coerceIn(1, 24 * 30))), by, apply)
            call.respondText(RevertJson.encode(r).toString(), ContentType.Application.Json)
        }

        // 編集記録（AI が人の編集を取り込むときに見る）
        get("/api/history/{path...}") {
            val path = call.pagePathOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest, "不正なページ名です")
            val m = wiki.meta(path) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respondText(metaJson(path, m).toString(), ContentType.Application.Json)
        }

        // 人が編集して、プラグインがまだ取り込んでいない説明ページ（?root=プラグインの階層 で絞れる）
        get("/api/human-edits") {
            val json = buildJsonArray {
                wiki.humanEdits(call.request.queryParameters["root"]).forEach { (path, m) ->
                    addJsonObject {
                        put("path", path)
                        put("by", m.humanEdit!!.by)
                        put("at", m.humanEdit.at.toString())
                        // AI が取り込んだら .md の先頭に書く印の行
                        put("mark", MergeMark.line(m.humanEdit.at))
                        put("pluginPending", m.pluginPending != null)
                        put("pageApi", wiki.config.baseUrl + "/api/pages/" + PagePaths.encodePath(path))
                    }
                }
            }
            call.respondText(json.toString(), ContentType.Application.Json)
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
                // 中継から届いたプラグインのページは、説明ページ（resource）か自動更新（live）か。無ければ人（API キーを持つ人）
                val source = when (call.request.header(RelayWiki.SOURCE_HEADER)) {
                    Source.RESOURCE.id -> Source.RESOURCE
                    Source.LIVE.id -> Source.LIVE
                    else -> Source.HUMAN
                }
                val result = wiki.write(
                    path, bytes.toString(call.request.contentCharset() ?: Charsets.UTF_8), source,
                    if (source == Source.HUMAN) "API" else null,
                    writer = if (source == Source.HUMAN) null else call.pluginWriter() ?: Owners.Writer("?", 0, local = false),
                )
                call.response.headers.append(HttpHeaders.Location, wiki.pageUrl(path))
                call.respond(
                    when {
                        result == PlugWikiCore.WriteResult.KEPT_HUMAN_EDIT -> HttpStatusCode.Accepted
                        result == PlugWikiCore.WriteResult.KEPT_OTHER_SERVER -> HttpStatusCode.Accepted
                        created -> HttpStatusCode.Created
                        else -> HttpStatusCode.NoContent
                    },
                )
            }

            delete("{path...}") {
                if (!call.authorized(wiki)) return@delete call.respond(HttpStatusCode.Unauthorized)
                val path = call.pagePathOrNull() ?: return@delete call.respond(HttpStatusCode.BadRequest, "不正なページ名です")
                // 中継サーバーのプラグインからの削除には印が付いている（古い版は送ったサーバーを名乗らない）
                val writer = if (call.request.header(RelayWiki.SOURCE_HEADER) != null) call.pluginWriter() ?: Owners.Writer("?", 0, local = false) else null
                call.respond(if (wiki.deletePage(path, writer)) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
            }
        }
    }
}

private fun ApplicationCall.filePathOrNull(wiki: PlugWikiCore): String? =
    wiki.fileStore().normalize(parameters.getAll("path").orEmpty().joinToString("/"))

/** 中継のサーバーのプラグインからの書き込みなら、送ったサーバーと優先度（名乗っていなければ null） */
private fun ApplicationCall.pluginWriter(): Owners.Writer? {
    val server = request.header(RelayWiki.SERVER_HEADER)?.trim()?.takeIf { WikiConfig.validServerId(it) } ?: return null
    return Owners.Writer(server, request.header(RelayWiki.PRIORITY_HEADER)?.trim()?.toIntOrNull() ?: 0, local = false)
}

private fun ApplicationCall.pagePathOrNull(): String? =
    PagePaths.normalize(parameters.getAll("path").orEmpty().joinToString("/"))

/** `Authorization: Bearer <api-key>` を確認する */
/** 回数制限で数えないもの（ページを開くと一緒にたくさん読まれる、軽いファイル） */
/** マイクラがサーバーのリソースパックを落とすときの通信か（X-Minecraft-* のヘッダーを付けてくる） */
private fun ApplicationCall.fromMinecraft(): Boolean =
    request.headers.names().any { it.startsWith("X-Minecraft-", ignoreCase = true) } ||
        request.headers[HttpHeaders.UserAgent].orEmpty().startsWith("Minecraft", ignoreCase = true)

private val RATE_FREE_PREFIXES = listOf("/static/", EMOJI_PREFIX, "/files/", ImageInbox.PREFIX, "/favicon", DownloadStore.PREFIX, AppProtocol.PREFIX)

/** 接続してきた相手の IP（X-Forwarded-For は信じない。偽れるため） */
private fun downloadJson(d: com.eastcompany.eastsub.plugWiki.api.DownloadInfo) = buildJsonObject {
    put("server", d.server)
    put("name", d.name)
    put("url", d.url)
    put("sha1", d.sha1)
    put("size", d.size)
    put("updatedAt", d.updatedAt.toString())
}

internal fun ApplicationCall.clientIp(): String = request.origin.remoteAddress

/** ファイルを送り、最後まで送れたか（途中で切れたか）を [done] に知らせる */
private class TrackedFileContent(
    private val file: java.nio.file.Path,
    private val done: (completed: Boolean, bytes: Long) -> Unit,
) : io.ktor.http.content.OutgoingContent.WriteChannelContent() {
    override val contentType: ContentType = ContentType.Application.Zip
    override val contentLength: Long = java.nio.file.Files.size(file)

    override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
        var sent = 0L
        var completed = false
        try {
            withContext(Dispatchers.IO) { java.nio.file.Files.newInputStream(file) }.use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = withContext(Dispatchers.IO) { input.read(buf) }
                    if (n < 0) break
                    channel.writeFully(buf, 0, n)
                    sent += n
                }
                channel.flush()
                completed = true
            }
        } finally {
            done(completed, sent)
        }
    }
}

/** 管理の操作を呼んで、{"ok": …, "lines": [...]} で返す */
private suspend fun ApplicationCall.respondAdmin(wiki: PlugWikiCore, action: String) {
    val admin = wiki.remoteAdmin
        ?: return respondAdminLines(HttpStatusCode.NotFound, false, listOf(RemoteAdmin.NOT_STANDALONE))
    try {
        val lines = withContext(Dispatchers.IO) {
            when (action) {
                "status" -> admin.status()
                "reload" -> admin.reload()
                "restart" -> admin.restart()
                "update" -> admin.update()
                else -> admin.rollback()
            }
        }
        respondAdminLines(HttpStatusCode.OK, true, lines)
    } catch (e: IllegalStateException) {
        respondAdminLines(HttpStatusCode.Conflict, false, listOf(e.message ?: e.toString()))
    }
}

private suspend fun ApplicationCall.respondAdminLines(status: HttpStatusCode, ok: Boolean, lines: List<String>) {
    val json = buildJsonObject {
        put("ok", ok)
        put("lines", buildJsonArray { lines.forEach { add(it) } })
    }
    respondText(json.toString(), ContentType.Application.Json, status)
}

private suspend fun ApplicationCall.respondTooMany() {
    response.headers.append(HttpHeaders.RetryAfter, "60")
    respondText("アクセスが多すぎます。1 分ほど待ってから開き直してください。", ContentType.Text.Plain.withCharset(Charsets.UTF_8), HttpStatusCode.TooManyRequests)
}

internal fun ApplicationCall.authorized(wiki: PlugWikiCore): Boolean {
    val key = wiki.config.apiKey
    if (key.isBlank()) return false
    val given = request.header(HttpHeaders.Authorization)?.removePrefix("Bearer ")?.trim() ?: return false
    return MessageDigest.isEqual(given.toByteArray(), key.toByteArray())
}

private fun metaJson(path: String, m: PageMeta) = buildJsonObject {
    put("path", path)
    put("kind", m.kind?.id)
    m.humanEdit?.let { h -> put("humanEdit", buildJsonObject { put("by", h.by); put("at", h.at.toString()); put("mark", MergeMark.line(h.at)) }) }
    put("pluginPending", m.pluginPending != null)
    put("history", buildJsonArray {
        m.history.forEach { e ->
            addJsonObject { put("at", e.at.toString()); put("source", e.source.id); e.by?.let { put("by", it) }; put("note", e.note) }
        }
    })
}

private fun escapeHtml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** ログアウトのあとに戻る先として使ってよいか（このサイトの中だけ） */
internal fun safeBack(url: String): Boolean =
    url.startsWith("/") && !url.startsWith("//") && !url.contains('\\') && url.none { it.isISOControl() }
