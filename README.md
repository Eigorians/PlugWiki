# PlugWiki

プラグインから API でページを作れる、atwiki 風の Wiki。Paper サーバーの中で Web サーバー（既定ポート 8080）として動きます。

## モジュール

| モジュール | 役割 |
|:--|:--|
| `plugwiki-api` | 他プラグインが `compileOnly` で使うインターフェース（依存なし） |
| `plugwiki-client` | 各プラグインにコピーして使う送信用の 1 ファイル（`PlugWikiClient.java`）。キー不要で、同じサーバーの PlugWiki に渡す |
| `plugwiki-core` | Wiki 本体。Web サーバー（Ktor）、ページ保存、Markdown 描画、中継モード。Bukkit に依存しない |
| `plugwiki-paper` | Paper プラグイン。core を起動してコマンドとサービスを登録する |
| `plugwiki-velocity` | Velocity プラグイン。Paper 版と同じ config.yml で動き、コマンドは `/vwiki` |
| `plugwiki-standalone` | マイクラなしで起動（見た目の確認用、独自サーバーへの移行用） |

## ビルド

```
./gradlew build
```

できるファイル:

- Paper: `plugwiki-paper/build/libs/PlugWiki-<version>.jar`
- Velocity: `plugwiki-velocity/build/libs/PlugWiki-Velocity-<version>.jar`（`plugins/plugwiki/config.yml` に設定ができる）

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

## 他プラグインから使う

プラグインは同じサーバーの PlugWiki にページを渡すだけで、API キーも Wiki の URL も持ちません。ゲーム内のデータ（ショップ、座標など）が変わったときに送れば、Wiki がその場で更新されます。

1. `plugwiki-client/.../PlugWikiClient.java`（Wiki の `/download/PlugWikiClient.java` からも取れる）を自分のプラグインにコピーし、`package` を書き換える。依存の追加は不要で、plugin.yml / paper-plugin.yml のどちらでも動く
2. 説明のページは `src/main/resources/wiki/*.md` に置くと、起動時にまとめて送られる（`wiki/index.md` → root、`wiki/更新履歴.md` → root/更新履歴）
3. データが変わったら `putPage`

```java
wiki = new PlugWikiClient(this, getConfig().getString("wiki-root", "MyPlugin"));
wiki.publishResources();
wiki.putPage("ショップ", buildShopMarkdown()); // MyPlugin/ショップ。すぐ戻り、裏で送る
```

`PlugWikiApi`（`plugwiki-api`）を ServicesManager から直接使うこともできますが、plugin.yml 形式のプラグインからはクラスが見えない場合があるので、通常は PlugWikiClient を使ってください。

### Velocity のプラグインから使う

PlugWikiClient は Paper 用なので、Velocity では `plugwiki-api` を `compileOnly` にして、velocity-plugin.json で `plugwiki` に依存し、PlugWiki のインスタンスを `PlugWikiApi` として使います。

```kotlin
val wiki = proxy.pluginManager.getPlugin("plugwiki").get().instance.get() as PlugWikiApi
wiki.putPage("MyPlugin/ネットワーク", markdown)
```

### 中継モード（Wiki を置かないサーバー）

ロビーやミニゲームなど別のサーバーにも PlugWiki を入れ、`mode: relay` にすると、そのサーバーのプラグインが送ったページを PlugWiki がメインの Wiki へ転送します。API キーを持つのは中継の PlugWiki だけです。

```yaml
mode: relay
relay-url: "https://wiki.example.com"   # メインの public-url
api-key: "メインの api-key"
```

メインに届かない間の書き込みは覚えておき、`relay-retry-seconds` ごとに送り直します（同じページは最新の内容だけ。サーバーを止めると送信待ちは消えます）。

## Minecraft の絵文字

本文に `:diamond:` のように書くと、Minecraft のアイテム・ブロックの画像が文字の大きさで表示されます（名前は Material の ID の小文字）。使える名前は `/emoji` で一覧できます。

画像はリポジトリには含めません。初回起動時に Mojang の公式配布元からサーバーと同じバージョンのクライアント jar を取得し、`item` と `block` の画像だけを `plugins/PlugWiki/textures/<バージョン>/` に取り出します（jar は消します）。取得は裏で行うので起動は遅くならず、2 回目以降はダウンロードしません。`config.yml` の `mc-emoji: false` で無効にできます。

## HTTP API

書き込みには `config.yml` の `api-key` が必要です（初回起動時に自動で作成されます）。

| メソッド | パス | 内容 |
|:--|:--|:--|
| GET | `/api/pages` | ページ一覧（JSON） |
| GET | `/api/pages/{ページ名}` | 本文（Markdown） |
| PUT | `/api/pages/{ページ名}` | 作成・上書き（本文を Markdown で送る）。作成は 201、上書きは 204 |
| DELETE | `/api/pages/{ページ名}` | 削除 |
| GET | `/api/files` | 画像の一覧（JSON） |
| GET | `/api/emoji` | 使える絵文字の名前（JSON: `ready` / `version` / `names`） |
| PUT | `/api/files/{ファイル名}` | 画像を送る（png / jpg / gif / webp、1 枚 5 MB まで） |
| DELETE | `/api/files/{ファイル名}` | 画像を削除 |
| GET | `/download/PlugWiki.jar` | PlugWiki 本体の jar（Paper で動いているときだけ。連携するプラグインのテストサーバー用） |
| GET | `/download/PlugWikiClient.java` | 各プラグインにコピーする送信用のソース |
| GET | `/download/plugwiki-api.jar` | 他プラグイン用の API の jar |
| GET | `/download/ai-guide.md` | AI 向けの連携ガイド |

画像は `plugins/PlugWiki/files` に保存され、`/files/{ファイル名}` で配信されます。ページには `![説明](/files/サッカー/ball.png)` と書いて貼ります。SVG はスクリプトを含められるため受け付けません。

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

Velocity 版では、バックエンドの Paper 版と区別するために `/vwiki`、`/vwiki status`、`/vwiki reload` です（権限は同じ `plugwiki.admin`）。

## 公開するとき

- ポート 8080 を外部に開けるか、nginx や Cloudflare Tunnel を前に置いて HTTPS にしてください
- 外から見た URL を `public-url` に設定すると、`/plugwiki` や API が返すリンクがその URL になります
- `api-key` は他人に教えないでください
