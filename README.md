# PlugWiki

プラグインから API でページを作れる、atwiki 風の Wiki。Paper サーバーの中で Web サーバー（既定ポート 8080）として動きます。

## モジュール

| モジュール | 役割 |
|:--|:--|
| `plugwiki-api` | 他プラグインが `compileOnly` で使うインターフェース（依存なし） |
| `plugwiki-core` | Wiki 本体。Web サーバー（Ktor）、ページ保存、Markdown 描画。Bukkit に依存しない |
| `plugwiki-paper` | Paper プラグイン。core を起動してコマンドとサービスを登録する |
| `plugwiki-standalone` | マイクラなしで起動（見た目の確認用、独自サーバーへの移行用） |

Velocity 版を作るときは `plugwiki-velocity` を足して、core の `PlugWikiCore` を起動するだけで済みます。

## ビルド

```
./gradlew build
```

できるファイル: `plugwiki-paper/build/libs/PlugWiki-<version>.jar`

見た目だけ確認したいとき（`run/standalone/pages` にデータを作成）:

```
./gradlew :plugwiki-standalone:run
```

## ページの置き方

`plugins/PlugWiki/pages/` 以下のファイルがそのままページになります。置けばすぐに反映され、再起動は不要です。

| ファイル | URL |
|:--|:--|
| `index.md` | `/`（トップページ） |
| `shop/weapons.md` | `/pages/shop/weapons` |
| `メモ.txt` | `/pages/メモ`（.txt も可、UTF-8 で保存） |
| `_menu.md` | 左カラムの「記事メニュー」 |
| `_rightmenu.md` | 記事メニューの下に出る追加のメニュー（任意） |

1 行目の `# 見出し` がページのタイトルになります。`#contents` だけの行で目次、`#region` 〜 `#endregion` で折りたたみになります（どちらも atwiki と同じ書き方）。記法の詳細は Wiki 内の「記法ガイド」ページを見てください。

## atwiki の記事メニューを取り込む

`config.yml` に atwiki のメニュー用ページの URL を書くと、記事メニューを定期的に取得して `_menu.md` に書き込みます。

```yaml
atwiki-menu-url: "https://w.atwiki.jp/alphabbs/pages/2.html"
atwiki-menu-interval-minutes: 5
```

- リンク先は atwiki のページのままです。`+` で開く折りたたみ（`#region`）もそのまま再現します
- 中身が変わったときだけ書き込み、取得に失敗したときは今のメニューを残します
- 有効にしている間は `_menu.md` を手で編集しても上書きされます

## 他プラグインから使う（同じ Paper サーバー）

```kotlin
// build.gradle.kts
compileOnly(files("libs/plugwiki-api-1.0-SNAPSHOT.jar"))
```

```yaml
# 使う側の paper-plugin.yml
dependencies:
  server:
    PlugWiki:
      load: BEFORE
      required: true
      join-classpath: true
```

```kotlin
val wiki = server.servicesManager.load(PlugWikiApi::class.java) ?: return
wiki.putPage("shop/weapons", buildString {
    appendLine("# 武器ショップ")
    appendLine("| アイテム | 価格 |")
    appendLine("|:--|--:|")
    items.forEach { appendLine("| ${it.name} | ${it.price} |") }
})
```

`putPage` はファイルに書き込むだけなので、メインスレッドから呼んでも問題ありません。大量に書くときは非同期で呼んでください。

## HTTP API

書き込みには `config.yml` の `api-key` が必要です（初回起動時に自動で作成されます）。

| メソッド | パス | 内容 |
|:--|:--|:--|
| GET | `/api/pages` | ページ一覧（JSON） |
| GET | `/api/pages/{ページ名}` | 本文（Markdown） |
| PUT | `/api/pages/{ページ名}` | 作成・上書き（本文を Markdown で送る）。作成は 201、上書きは 204 |
| DELETE | `/api/pages/{ページ名}` | 削除 |

```
curl -X PUT -H "Authorization: Bearer <api-key>" -H "Content-Type: text/markdown; charset=utf-8" --data-binary @weapons.md http://localhost:8080/api/pages/shop/weapons
```

Windows の curl は、コマンドラインに直接書いた日本語を Shift_JIS で送ってしまいます。本文はファイルに保存して `--data-binary @ファイル` で送ってください。

## コマンド

| コマンド | 権限 | 内容 |
|:--|:--|:--|
| `/plugwiki`（`/wiki`） | 誰でも | Wiki の URL をクリックできる形で表示 |
| `/plugwiki status` | `plugwiki.admin` | 起動状態とページ数 |
| `/plugwiki reload` | `plugwiki.admin` | config.yml を読み直して再起動 |

## 公開するとき

- ポート 8080 を外部に開けるか、nginx や Cloudflare Tunnel を前に置いて HTTPS にしてください
- 外から見た URL を `public-url` に設定すると、`/plugwiki` や API が返すリンクがその URL になります
- `api-key` は他人に教えないでください
