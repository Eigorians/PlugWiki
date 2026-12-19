package com.eastcompany.eastsub.plugWiki.core

import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.text.Charsets.UTF_8

/** ページ名の検証と URL 変換。 */
object PagePaths {
    const val INDEX = "index"
    const val MENU = "_menu"
    /** リソースパックの絵文字を全部並べたページ（読み込むたびに自動で作る） */
    const val PACK_EMOJI = "リソースパックの絵文字"
    /** プラグインが足したレシピの一覧（Paper が起動時に作る） */
    const val RECIPES = "recipes"
    const val RIGHT_MENU = "_rightmenu"
    /** あればダウンロード用の AI 指示書のひな形として使う */
    const val AI_GUIDE = "_aiguide"
    const val AI_GUIDE_DOWNLOAD = "/download/ai-guide.md"
    /** 指示書の全文（ブラウザや curl でそのまま表示する。AI はここから最新版を取る） */
    const val AI_GUIDE_RAW = "/ai-guide.md"
    /** AI に貼る案内文とコピーボタンのページ */
    const val AI_PAGE = "/ai"
    /** 指示書と PlugWikiClient.java の版（AI が手元の指示書が最新か確かめる） */
    const val AI_GUIDE_VERSION = "/api/ai-guide/version"
    const val API_JAR_DOWNLOAD = "/download/plugwiki-api.jar"
    const val CLIENT_DOWNLOAD = "/download/PlugWikiClient.java"
    /** PlugWiki 本体の jar（連携するプラグインのテストサーバー用） */
    const val PLUGIN_JAR_DOWNLOAD = "/download/PlugWiki.jar"
    /** GitHub の最新リリースの jar */
    const val GITHUB_RELEASE_JAR = "https://github.com/a-server-dev/PlugWiki/releases/latest/download/PlugWiki.jar"

    /** GitHub に置いた指示書のひな形（{{WIKI_URL}} などは埋まっていない共通版） */
    fun githubGuideUrl(ref: String) =
        "https://raw.githubusercontent.com/a-server-dev/PlugWiki/$ref/plugwiki-core/src/main/resources/plugwiki/ai-guide.md"

    private const val MAX_LENGTH = 200

    // Windows でファイル名に使えない文字と制御文字
    private val FORBIDDEN = Regex("""[\\:*?"<>|\u0000-\u001f\u007f]""")

    /** 正規化したページ名を返す。不正なら null。 */
    fun normalize(raw: String): String? {
        val segments = raw.trim().trim('/').split('/')
        for (s in segments) {
            if (s.isBlank() || s != s.trim() || s == "." || s == ".." || s.endsWith('.')) return null
            if (FORBIDDEN.containsMatchIn(s)) return null
        }
        val path = segments.joinToString("/")
        return path.takeIf { it.length <= MAX_LENGTH }
    }

    fun require(raw: String): String =
        normalize(raw) ?: throw IllegalArgumentException("不正なページ名です: $raw")

    /** `_` で始まる特別なページか（`Shop/_parts/在庫` のように、途中の階層が `_` で始まるものも含む） */
    fun isSpecial(path: String): Boolean = path.split('/').any { it.startsWith('_') }

    /** 部品を置く階層の名前（`<階層>/_parts/<部品名>`） */
    const val PARTS_DIR = "_parts"

    /** 部品のページか */
    fun isPart(path: String): Boolean = path.split('/').let { s -> s.size >= 2 && s[s.size - 2] == PARTS_DIR }

    /**
     * `#part(名前)` の部品を探す順番。
     * - `名前` だけ → このページ、その親、… の `_parts/名前`（近いものが先）
     * - `階層/名前` → `階層/_parts/名前` だけ
     */
    fun partCandidates(pagePath: String?, ref: String): List<String> {
        val r = normalize(ref) ?: return emptyList()
        if ('/' in r) return listOfNotNull(normalize(r.substringBeforeLast('/') + "/$PARTS_DIR/" + r.substringAfterLast('/')))
        val segs = pagePath?.let(::normalize)?.takeUnless { it == INDEX }?.split('/').orEmpty()
        return (segs.size downTo 0).mapNotNull { n ->
            normalize((segs.take(n) + PARTS_DIR + r).joinToString("/"))
        }
    }

    /** ページの URL パス（/pages/...）。トップページは / */
    fun urlPath(path: String): String =
        if (path == INDEX) "/" else "/pages/" + path.split('/').joinToString("/") { encode(it) }

    /** 画像の URL パス（/files/...） */
    fun fileUrlPath(path: String): String = "/files/" + path.split('/').joinToString("/") { encode(it) }

    /** urlPath の逆変換。ページへのリンクでなければ null */
    fun fromUrlPath(url: String): String? {
        if (url == "/") return INDEX
        if (!url.startsWith("/pages/")) return null
        val raw = url.removePrefix("/pages/").substringBefore('#').substringBefore('?')
        return normalize(raw.split('/').joinToString("/") { URLDecoder.decode(it, UTF_8) })
    }

    /** API の URL パス用に、ページ名・ファイル名の区切りごとにエンコードする */
    fun encodePath(path: String): String = path.split('/').joinToString("/") { encode(it) }

    private fun encode(segment: String) = URLEncoder.encode(segment, UTF_8).replace("+", "%20")
}
