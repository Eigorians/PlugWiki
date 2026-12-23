package com.eastcompany.eastsub.plugWiki.api

import java.util.UUID
import java.util.function.Consumer

/**
 * プラグインが Wiki の `/app/<名前>/` に出す、自分の画面（PlugWiki 1.2.3 から）。
 *
 * その URL の下に来たアクセスは、PlugWiki が中身を見ずにそのまま [handle] に渡す。HTML・JavaScript・CSS・画像など、
 * 何を返すか、クリックや入力をどう扱うかは、すべてプラグインが決める。[PlugWikiApi.registerApp] で登録する。
 *
 * - Wiki のページには `#app(名前)` と書くと、その画面を埋め込める（`#app(名前/下のパス, 高さ)` も）。
 * - 中継モードでも、Paper の方からメインの Wiki へつなぐので、Paper でポートを開ける必要はない。
 * - 画面は Wiki から切り離して（sandbox）出す。画面の JavaScript からは Wiki のログインは使えない。
 *   誰が見ているかは [AppRequest.viewer] で PlugWiki が教える。
 * - 画面の中の URL は、相対パス（`api/buy`、`./style.css`、`new WebSocket("live")` など）で書く。
 *   `/app/名前/...` のような `/` で始まる書き方をすると、見ている人がわからなくなる（[AppRequest.viewer] が null になる）。
 *
 * [handle] と [onSocket] は PlugWiki のスレッドから呼ぶ。プレイヤーやワールドに触るときは、メインスレッドに移す。
 */
interface WikiApp {
    /** HTTP のアクセス 1 つに答える。時間がかかってもよいが、30 秒で打ち切る。 */
    fun handle(request: AppRequest): AppResponse

    /**
     * 画面の JavaScript が WebSocket をつないできた（`new WebSocket("live")` など）。
     * 受け付けないなら閉じる（既定）。やりとりは文字だけ（バイナリーは送れない）。
     */
    fun onSocket(socket: AppSocket) {
        socket.close()
    }
}

/**
 * 画面を見ている人。Wiki の「編集の許可」（ゲーム内の `/wiki login` のリンク）を受けたブラウザーだけ。
 * @property name マイクラの名前
 * @property uuid マイクラの UUID（古い PlugWiki が出したリンクでは null）
 * @property admin リンクを出したときに `plugwiki.admin` を持っていたか（Wiki の設定の管理者も）
 */
data class Viewer(val name: String, val uuid: UUID?, val admin: Boolean)

/**
 * 画面へのアクセス。
 * @property method `GET`、`POST` など
 * @property path `/app/名前` より後ろ（`/` で始まる。画面のいちばん上は `/`）
 * @property query `?` より後ろ（無ければ空）
 * @property headers ブラウザーが送ってきたヘッダー（名前は小文字）。クッキーと認証のヘッダーは入らない
 * @property body 送られてきた中身（POST のフォームや JSON）。8 MB まで
 * @property viewer 見ている人。編集の許可の無い人や、`/` で始まる URL から来たアクセスでは null
 */
class AppRequest(
    val method: String,
    val path: String,
    val query: String,
    val headers: Map<String, String>,
    val body: ByteArray,
    val viewer: Viewer?,
) {
    /** [body] を UTF-8 の文字として */
    val bodyText: String get() = String(body, Charsets.UTF_8)

    /** `?a=1&b=2` やフォームの中身（`a=1&b=2`）を読む。同じ名前が複数あれば最後のもの */
    fun params(): Map<String, String> {
        val form = headers["content-type"]?.startsWith("application/x-www-form-urlencoded") == true
        val all = listOf(query) + if (form) listOf(bodyText) else emptyList()
        val out = LinkedHashMap<String, String>()
        for (s in all) for (pair in s.split('&')) {
            if (pair.isEmpty()) continue
            val i = pair.indexOf('=')
            val k = java.net.URLDecoder.decode(if (i < 0) pair else pair.substring(0, i), Charsets.UTF_8)
            val v = if (i < 0) "" else java.net.URLDecoder.decode(pair.substring(i + 1), Charsets.UTF_8)
            out[k] = v
        }
        return out
    }
}

/**
 * 画面の答え。16 MB まで。
 * `Set-Cookie` と `Content-Security-Policy` は PlugWiki が外す（Wiki のログインを守るため）。
 */
class AppResponse @JvmOverloads constructor(
    val status: Int = 200,
    val contentType: String = "text/html; charset=utf-8",
    val body: ByteArray = ByteArray(0),
    val headers: Map<String, String> = emptyMap(),
) {
    companion object {
        @JvmStatic fun html(html: String) = AppResponse(200, "text/html; charset=utf-8", html.toByteArray())
        @JvmStatic fun text(text: String) = AppResponse(200, "text/plain; charset=utf-8", text.toByteArray())
        @JvmStatic fun json(json: String) = AppResponse(200, "application/json; charset=utf-8", json.toByteArray())
        @JvmStatic fun css(css: String) = AppResponse(200, "text/css; charset=utf-8", css.toByteArray())
        @JvmStatic fun js(js: String) = AppResponse(200, "text/javascript; charset=utf-8", js.toByteArray())
        @JvmStatic fun bytes(contentType: String, data: ByteArray) = AppResponse(200, contentType, data)
        @JvmStatic fun notFound() = AppResponse(404, "text/plain; charset=utf-8", "見つかりません".toByteArray())

        /** 画面の中の別の場所へ移す。[location] は相対パスで（`./done` など） */
        @JvmStatic fun redirect(location: String) = AppResponse(303, "text/plain; charset=utf-8", ByteArray(0), mapOf("Location" to location))
    }
}

/** 画面の JavaScript とつないだ WebSocket。 */
interface AppSocket {
    /** つないだ URL の、`/app/名前` より後ろ */
    val path: String
    val query: String
    /** 見ている人（[AppRequest.viewer] と同じ） */
    val viewer: Viewer?
    val isOpen: Boolean

    /** 文字を送る。閉じていれば何もしない。どのスレッドから呼んでもよい */
    fun send(text: String)

    fun close()

    /** 画面から文字が届いたら呼ぶ（届いた順に、1 つずつ） */
    fun onMessage(listener: Consumer<String>)

    /** 閉じたら呼ぶ（画面を閉じた、サーバーとの線が切れた、など） */
    fun onClose(listener: Runnable)
}
