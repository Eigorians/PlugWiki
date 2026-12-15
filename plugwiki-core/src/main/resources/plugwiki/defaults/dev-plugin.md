# プラグインから使う

同じ Paper サーバーで動いているプラグインから、PlugWiki のページを作ったり直したりする方法です。

#contents

## 1. API の jar を参照する

API の jar はこの Wiki からダウンロードできます。動いている Wiki と同じバージョンです。

[plugwiki-api.jar をダウンロード](/download/plugwiki-api.jar)

プロジェクトの `libs` フォルダに保存し、`compileOnly` で参照します。実体はサーバー上の PlugWiki にあるので、自分の jar には同梱しません。

```
// build.gradle.kts
dependencies {
    compileOnly(files("libs/plugwiki-api.jar"))
}
```

AI に連携を頼むときは、[[AI に編集を頼む>開発者向け/AI に編集を頼む]] の指示書を渡せば、AI がこの jar の取得から組み込みまで行えます。

## 2. 依存を宣言する

### paper-plugin.yml の場合

```
dependencies:
  server:
    PlugWiki:
      load: BEFORE
      required: false     # PlugWiki が無くても動かすなら false
      join-classpath: true
```

### plugin.yml の場合

```
softdepend: [PlugWiki]
```

PlugWiki は paper-plugin 形式です。plugin.yml 形式のプラグインから PlugWiki のクラスが見えない場合は、[[HTTP API>開発者向け/HTTP API]] を使ってください。

## 3. ページを書く

ServicesManager から `PlugWikiApi` を取り出して呼びます。例はショップの一覧ページを作るものです。

```
import com.eastcompany.eastsub.plugWiki.api.PlugWikiApi

fun updateShopPage() {
    val wiki = server.servicesManager.load(PlugWikiApi::class.java) ?: return // PlugWiki が無ければ何もしない
    val md = buildString {
        appendLine("# アドミンショップ")
        appendLine()
        appendLine("| アイテム | 価格 | 在庫 |")
        appendLine("|:--|--:|--:|")
        shopItems.forEach { appendLine("| ${it.name} | ${it.price} | ${it.stock} |") }
    }
    // ファイル書き込みなので念のため非同期で
    server.scheduler.runTaskAsynchronously(plugin, Runnable { wiki.putPage("ショップ/アドミン", md) })
}
```

## 使えるメソッド

| メソッド | 動き |
|:--|:--|
| `putPage(ページ名, 本文)` | 作成、または丸ごと上書き |
| `getPage(ページ名)` | 今の本文（無ければ null） |
| `deletePage(ページ名)` | 削除 |
| `listPages()` | ページ一覧（`path` / `title` / `lastModified`） |
| `pageUrl(ページ名)` | ページの URL（ゲーム内でリンクを出すときに） |
| `putFile(ファイル名, バイト列)` | 画像を保存（png / jpg / gif / webp） |
| `deleteFile(ファイル名)` | 画像を削除 |
| `listFiles()` | 画像の一覧 |
| `fileUrl(ファイル名)` | 画像の URL |

ページ名が不正（`..` を含むなど）なときは `putPage` が、画像の形式やサイズが不正なときは `putFile` が `IllegalArgumentException` を投げます。

## Minecraft の絵文字を使う

本文に `:名前:` と書くと、Minecraft のアイテム・ブロックの画像が表示されます。名前は Material の ID なので、そのまま組み立てられます。

```
val rows = items.joinToString("\n") { "| :${it.material.key.key}: ${it.name} | ${it.price} |" }
```

## 画像を載せる

```
// プラグインの jar に入っている画像を Wiki に送り、ページに貼る
val png = getResource("wiki/ball.png")!!.readBytes()
wiki.putFile("$root/ball.png", png)
wiki.putPage(root, "# サッカー\n\n![ボール](/files/$root/ball.png)\n")
```

## ゲーム内にリンクを出す

```
val url = wiki.pageUrl("ショップ/アドミン")
player.sendMessage(
    Component.text("ショップの一覧はこちら", NamedTextColor.AQUA)
        .clickEvent(ClickEvent.openUrl(url))
)
```

本文の書き方は [[記法ガイド]] を見てください。
