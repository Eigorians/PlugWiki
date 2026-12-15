package com.eastcompany.eastsub.plugWiki.core

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import kotlinx.html.DIV
import kotlinx.html.InputType
import kotlinx.html.code
import kotlinx.html.img
import kotlinx.html.input
import kotlinx.html.script
import kotlinx.html.span
import kotlinx.html.classes
import kotlinx.html.a
import kotlinx.html.body
import kotlinx.html.div
import kotlinx.html.footer
import kotlinx.html.h1
import kotlinx.html.head
import kotlinx.html.header
import kotlinx.html.id
import kotlinx.html.lang
import kotlinx.html.li
import kotlinx.html.link
import kotlinx.html.meta
import kotlinx.html.nav
import kotlinx.html.p
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.time
import kotlinx.html.title
import kotlinx.html.tr
import kotlinx.html.ul
import kotlinx.html.unsafe
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val DATE_TIME = DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm")

private fun Instant.format(f: DateTimeFormatter): String = f.format(atZone(ZoneId.systemDefault()))

/** 「3日前」のような相対表示 */
internal fun Instant.ago(now: Instant = Instant.now()): String {
    val d = Duration.between(this, now)
    return when {
        d.toMinutes() < 1 -> "たった今"
        d.toHours() < 1 -> "${d.toMinutes()}分前"
        d.toDays() < 1 -> "${d.toHours()}時間前"
        else -> "${d.toDays()}日前"
    }
}

/** パンくず（サイト名 > 親ページ > このページ） */
private class Crumb(val label: String, val href: String?)

/**
 * atwiki 風の 2 カラムレイアウト。
 *
 * ```
 * ヘッドバー（暗い帯）
 * サイト名ヘッダー
 * パンくず
 * ┌左カラム──────┐┌本文カード───────────┐
 * │記事メニュー     ││ページ情報（タイトル・更新日）│
 * │最近更新されたページ││本文                  │
 * └──────────┘└──────────────┘
 * フッター
 * ```
 */
private suspend fun ApplicationCall.respondWiki(
    wiki: PlugWikiCore,
    pageTitle: String,
    crumbs: List<Crumb>,
    status: HttpStatusCode = HttpStatusCode.OK,
    main: DIV.() -> Unit,
) {
    val chrome = wiki.chrome()
    val now = Instant.now()
    respondHtml(status) {
        lang = "ja"
        head {
            meta(charset = "utf-8")
            meta(name = "viewport", content = "width=device-width, initial-scale=1")
            title { +"$pageTitle - ${chrome.siteTitle}" }
            link(rel = "stylesheet", href = "/static/wiki.css")
        }
        body {
            header {
                id = "headbar"
                nav {
                    a(href = "/", classes = "brand") { +chrome.siteTitle }
                    ul("headbar-menu") {
                        li { a(href = "/list") { +"ページ一覧" } }
                        li { a(href = PagePaths.urlPath("記法ガイド")) { +"ヘルプ" } }
                        li { a(href = "/emoji") { +"絵文字" } }
                    }
                }
            }
            div {
                id = "site-header"
                a(href = "/", classes = "site-icon") { +chrome.siteTitle.take(1) }
                a(href = "/", classes = "site-name") { +chrome.siteTitle }
                div("shortcuts") {
                    a(href = "/list") { +"ページ一覧" }
                }
            }
            div {
                id = "breadcrumb"
                ul {
                    crumbs.forEach { c ->
                        li { if (c.href != null) a(href = c.href) { +c.label } else +c.label }
                    }
                }
            }
            div {
                id = "page-bg"
                div {
                    id = "container"
                    div {
                        id = "main-column"
                        div("card") { main() }
                    }
                    div {
                        id = "left-column"
                        div("card") {
                            div("list-title") { +"記事メニュー" }
                            div("wiki-body") {
                                id = "menubar"
                                unsafe { +chrome.menuHtml }
                            }
                        }
                        chrome.rightMenuHtml?.let { html ->
                            div("card") {
                                div("wiki-body") {
                                    id = "submenu"
                                    unsafe { +html }
                                }
                            }
                        }
                        div("card") {
                            div("list-title icon-update") { +"最近更新されたページ" }
                            ul("recent-list") {
                                chrome.recent.forEach { page ->
                                    li {
                                        a(href = PagePaths.urlPath(page.path)) {
                                            p { +page.lastModified.ago(now) }
                                            +page.title
                                        }
                                    }
                                }
                            }
                            div("more-button") { a(href = "/list") { +"もっと見る" } }
                        }
                    }
                }
            }
            footer {
                id = "footer"
                ul {
                    li { a(href = "/") { +"このWikiのTOPへ" } }
                    li { a(href = "/list") { +"全ページ一覧" } }
                }
                p { +"Powered by PlugWiki" }
            }
        }
    }
}

/** ページ上部の情報欄（サイト名・タイトル・最終更新） */
private fun DIV.pageInfo(siteTitle: String, title: String, updated: Instant?) {
    div("page-info") {
        p("small") { +siteTitle }
        h1("page-name") { +title }
        if (updated != null) {
            p("small") {
                +"最終更新："
                time { +updated.format(DATE_TIME) }
            }
        }
    }
}

private fun crumbsFor(wiki: PlugWikiCore, path: String, title: String): List<Crumb> {
    val site = Crumb(wiki.config.title, "/")
    if (path == PagePaths.INDEX) return listOf(site)
    val segments = path.split('/')
    val parents = (1 until segments.size).map { i ->
        val parent = segments.take(i).joinToString("/")
        Crumb(segments[i - 1], if (wiki.pageExists(parent)) PagePaths.urlPath(parent) else null)
    }
    return listOf(site) + parents + Crumb(title, null)
}

internal suspend fun ApplicationCall.respondPage(wiki: PlugWikiCore, path: String) {
    val page = wiki.renderPage(path) ?: return respondNotFound(wiki, path)
    respondWiki(wiki, page.title, crumbsFor(wiki, path, page.title)) {
        pageInfo(wiki.config.title, page.title, page.lastModified)
        div("wiki-body") {
            id = "wikibody"
            unsafe { +page.html }
        }
    }
}

internal suspend fun ApplicationCall.respondNotFound(wiki: PlugWikiCore, path: String) {
    respondWiki(wiki, path, crumbsFor(wiki, path, path), HttpStatusCode.NotFound) {
        pageInfo(wiki.config.title, path, null)
        div("wiki-body") {
            id = "wikibody"
            p { +"このページはまだ作成されていません。" }
            p("note") { +"pages フォルダに「$path.md」を置くか、API で送ると作成されます。" }
        }
    }
}

internal suspend fun ApplicationCall.respondPageList(wiki: PlugWikiCore) {
    val pages = wiki.listPages().sortedBy { it.path }
    val crumbs = listOf(Crumb(wiki.config.title, "/"), Crumb("ページ一覧", null))
    respondWiki(wiki, "ページ一覧", crumbs) {
        pageInfo(wiki.config.title, "ページ一覧", null)
        div("wiki-body") {
            id = "wikibody"
            p { +"全 ${pages.size} ページ" }
            table {
                thead { tr { th { +"ページ" }; th { +"ページ名" }; th { +"最終更新" } } }
                tbody {
                    pages.forEach { p ->
                        tr {
                            td { a(href = PagePaths.urlPath(p.path)) { +p.title } }
                            td("path") { +p.path }
                            td { +p.lastModified.format(DATE_TIME) }
                        }
                    }
                }
            }
        }
    }
}

/** 使える Minecraft の絵文字の一覧。クリックすると `:名前:` をコピーする */
internal suspend fun ApplicationCall.respondEmojiList(wiki: PlugWikiCore) {
    val textures = wiki.textures()
    val names = textures?.names().orEmpty()
    val crumbs = listOf(Crumb(wiki.config.title, "/"), Crumb("絵文字一覧", null))
    respondWiki(wiki, "絵文字一覧", crumbs) {
        pageInfo(wiki.config.title, "絵文字一覧", null)
        div("wiki-body") {
            id = "wikibody"
            when {
                textures == null -> p { +"絵文字は無効になっています（config.yml の mc-emoji）。" }
                names.isEmpty() -> p { +"Minecraft の画像を準備しています。しばらくしてから開き直してください。" }
                else -> {
                    p {
                        +"Minecraft ${textures.resolvedVersion} の画像を、本文に "
                        code { +":diamond:" }
                        +" のように書くと絵文字で表示されます。名前は Material の ID（"
                        code { +"Material.DIAMOND_SWORD" }
                        +" → "
                        code { +":diamond_sword:" }
                        +"）です。クリックするとコピーできます。全 ${names.size} 個。"
                    }
                    input(type = InputType.search, classes = "emoji-search") {
                        id = "emoji-search"
                        placeholder = "名前で絞り込む（例: sword）"
                    }
                    ul("emoji-list") {
                        names.forEach { n ->
                            li {
                                attributes["data-name"] = n
                                title = ":$n:"
                                img(src = emojiUrl(n), alt = ":$n:", classes = "mc-emoji") { attributes["loading"] = "lazy" }
                                span { +n }
                            }
                        }
                    }
                    script {
                        unsafe {
                            +"""
                            (function(){
                              var q=document.getElementById('emoji-search'), items=document.querySelectorAll('.emoji-list li');
                              q.addEventListener('input',function(){var v=q.value.trim().toLowerCase();
                                items.forEach(function(li){li.style.display=li.dataset.name.indexOf(v)>=0?'':'none';});});
                              items.forEach(function(li){li.addEventListener('click',function(){
                                var t=':'+li.dataset.name+':'; if(navigator.clipboard) navigator.clipboard.writeText(t);
                                li.classList.add('copied'); setTimeout(function(){li.classList.remove('copied');},800);});});
                            })();
                            """.trimIndent()
                        }
                    }
                }
            }
        }
    }
}
