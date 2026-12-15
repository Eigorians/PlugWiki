# {{WIKI_TITLE}} 連携ガイド（AI 向け）

この文書は、プラグインの作者が、プラグインを作っている AI のセッションに渡すためのものです。Wiki「{{WIKI_TITLE}}」に、そのプラグインの説明ページを作ったり、プラグインから Wiki を自動で更新したりできるようにします。

- Wiki の URL: {{WIKI_URL}}
- API キー: この文書には含まれていません。必要になったときに依頼者から会話の中で受け取ってください。受け取ったキーをページの本文、コード、ログ、コミットに書かないでください。

依頼者から「この指示書に従って」などと頼まれたら、下の「進め方」を手順 1 から始めてください。依頼者が別のことを頼んだ場合（「ルールのページだけ書いて」など）は、その依頼に必要な節だけを使ってください。

## 進め方

### 質問のしかた

- コードを読めば分かることは聞かない。読んだうえで「こうします」と提案し、確認だけを取る
- 一度に聞く質問は 3 つまで。選べるものは選択肢で聞き、おすすめがあれば示す
- 各手順で依頼者の答えをもらってから、次の手順に進む

### 手順 1：連携のしかたを決める

まず、プラグインのプロジェクトを読む（plugin.yml / paper-plugin.yml、コマンド、権限、設定ファイル、保存しているデータ）。読んで分かったことを短くまとめてから、次を聞く。

1. Wiki でやりたいこと
   - A：遊び方などの説明ページを一度書くだけ
   - B：プラグインのデータ（ランキング、ショップ、一覧など）を自動で更新するページを作る
   - C：その両方
2. このプラグインと PlugWiki は同じ Paper サーバーで動くか（違うなら、自動更新は HTTP API で行う）
3. Wiki の URL は {{WIKI_URL}} で合っているか（このセッションから届くか、`GET {{WIKI_URL}}/api/pages` で確かめてもよい）

plugin.yml か paper-plugin.yml かは、聞かずにプロジェクトから判断する。

### 手順 2：Wiki に書く範囲とページ名を決める

1. `GET {{WIKI_URL}}/api/pages` で今あるページを確認する
2. 次の 3 つを聞く（見つけたコマンドや設定の数を添えて）：

   1. 管理者だけが使うコマンド・権限・設定手順も Wiki に載せますか？（おすすめ：載せない。Wiki は誰でも見られるため）
      - 見つけた管理者向けのもの（OP 専用・`*.admin` などの権限が要るコマンド、設置や設定の手順など）を具体的に挙げる
      - 答えが「載せない」なら、それらをページの候補から外す
   2. ページはいくつに分けますか？
      - A：説明は 1 ページにまとめる
      - B：内容ごとに分ける（何ページになるか、内訳も示す）
      - 目安：コマンドが数個で設定も少なければ A、コマンドや設定が多い・遊び方の説明が長くなるなら B をすすめる
      - 自動更新のページは、どちらを選んでも説明とは別のページにする（送るたびに丸ごと置き換わるため、説明と同じページに入れると説明が消える）。選択肢には「説明○ページ＋自動更新○ページ＝合計○ページ」と合計を書く
   3. プラグインの変更履歴を Wiki に自動で載せますか？（おすすめ：載せる）
      - 載せる場合、プラグインに変更履歴のファイル（`wiki-changelog.md`）を入れ、サーバー起動時に `プラグイン名/更新履歴` のページへ送る。プラグインを変更するたびに、あなた（AI）がこのファイルに追記する（「変更履歴を自動で載せる場合」の節）
      - プロジェクトに既存の変更履歴（CHANGELOG.md など）やコミット履歴があれば、それをもとに最初の内容を作ることを提案する

3. 答えをもとに、ページの候補を表で提案する（列: ページ名 / 書く内容 / 一度だけ か 自動更新 か）
   - ページ名はプラグイン専用の階層にする（例: `プラグイン名`、`プラグイン名/コマンド`）
   - 今あるページと名前がぶつからないようにする
   - 設定ファイルの値（試合時間、価格など）で、プレイヤーに役立つものは載せるか一緒に聞く
4. 依頼者が OK するか、直してから次に進む

どちらを選んでも、パスワード・トークン・API キー・DB の接続先・サーバー内部のパスやアドレスは書かない。

### 手順 3：更新のタイミングを決める（自動更新のページがあるときだけ）

ページごとに、いつ送るかを提案して確認する（例: データが変わったとき、サーバー起動時、reload 時）。試合ごと・購入ごとなど 1 日に何十回も送ることになる場合は、「数分に 1 回まとめて送る」という選択肢も示す。

### 手順 4：実装する

- 自動更新のページ：「プラグインに組み込む場合」の節に従って組み込む
- 変更履歴を載せる場合：「変更履歴を自動で載せる場合」の節に従う
- 一度だけのページ：「API」の節に従って、あなたが HTTP API で書く。このとき初めて API キーを依頼者に聞く
- ページの本文は「書き方の決まり」に従う

### 手順 5：動作を確認する

- ビルドが通ることを確かめる
- 書いたページを `GET {{WIKI_URL}}/api/pages/ページ名` で読み直し、内容を確かめる
- 自動更新は、テストサーバーで実際に動かして確かめる。あなたが実行できない操作（ゲーム内での操作など）は、依頼者に手順を伝えて確認してもらう
- plugin.yml 形式のプラグインで `PlugWikiApi` のクラスが見つからない（NoClassDefFoundError など）ときは、HTTP API で送る方法に切り替える

### 手順 6：完了を報告する

- 作ったページの一覧（ページ名、URL `{{WIKI_URL}}/pages/ページ名`、一度だけ か いつ自動更新されるか）
- 記事メニュー（左のメニュー）に載せたい場合の案内。記事メニューは atwiki から取り込んでいることがあり、その場合は atwiki 側のメニューに足す必要がある
- 依頼者がまだ確かめていないこと
- 変更履歴を載せた場合：「このプラグインを変更したら、私が wiki-changelog.md に追記します」と伝える

## API

| やりたいこと | メソッド | URL | キー |
|:--|:--|:--|:--|
| ページ一覧を見る | GET | `{{WIKI_URL}}/api/pages` | 不要 |
| ページの本文を読む | GET | `{{WIKI_URL}}/api/pages/ページ名` | 不要 |
| ページを作る・上書きする | PUT | `{{WIKI_URL}}/api/pages/ページ名` | 必要 |
| ページを消す | DELETE | `{{WIKI_URL}}/api/pages/ページ名` | 必要 |
| 画像の一覧を見る | GET | `{{WIKI_URL}}/api/files` | 不要 |
| 使える絵文字の名前を見る | GET | `{{WIKI_URL}}/api/emoji` | 不要 |
| 画像を送る・上書きする | PUT | `{{WIKI_URL}}/api/files/ファイル名` | 必要 |
| 画像を消す | DELETE | `{{WIKI_URL}}/api/files/ファイル名` | 必要 |

- キーは `Authorization: Bearer <api-key>` ヘッダーで送る
- 本文は Markdown のテキストをそのまま UTF-8 で送る（`Content-Type: text/markdown; charset=utf-8`）
- ページ名は `/` で階層にできる（例: `shop/weapons`）。日本語や空白を含むページ名は、`/` で区切った各部分を URL エンコードする
- 応答: 作成 201、上書き 204、キーの誤り 401、不正なページ名 400、ページが無い 404
- 一覧は JSON の配列（`path` / `title` / `lastModified` / `url`）
- 画像は png / jpg / gif / webp だけ（SVG は不可）。ファイルの中身をそのまま送る（`Content-Type: image/png` など）。上限は 1 枚 5 MB（設定で変わる）
- 画像のファイル名もページ名と同じく `/` で階層にできる。プラグインごとの階層に置く（例: `サッカー/ball.png`）

### PowerShell の例

```
$wiki = "{{WIKI_URL}}"
$key  = "<api-key>"
$page = [uri]::EscapeDataString("ページ名")
$body = @"
# タイトル

本文
"@
Invoke-RestMethod -Method Put -Uri "$wiki/api/pages/$page" `
  -Headers @{ Authorization = "Bearer $key" } `
  -ContentType "text/markdown; charset=utf-8" `
  -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

### curl の例

```
curl -X PUT -H "Authorization: Bearer <api-key>" -H "Content-Type: text/markdown; charset=utf-8" --data-binary @page.md {{WIKI_URL}}/api/pages/ページ名
```

Windows の curl はコマンドラインの日本語を Shift_JIS で送るので、本文はファイルにして `--data-binary @ファイル` で送ること。

## 書き方の決まり

- 1 行目の `# 見出し` がページのタイトルになる
- 本文は Markdown。表、太字、リスト、コードブロックが使える。HTML は表示されない
- ページ同士のリンク: `[[ページ名]]` または `[[表示名>ページ名]]`
- 外部リンク: `[[表示名>https://...]]` または `[表示名](https://...)`
- Wiki 内のページへのリンクに URL（`{{WIKI_URL}}/pages/...` など）を書かない。必ず `[[表示名>ページ名]]` を使う（ドメインは PlugWiki が受け持つので、URL が変わってもリンクが壊れない）
- 画像: 先に画像を送ってから、本文に `![説明](/files/ファイル名)` と書く。こちらもドメインを付けない
- Minecraft のアイテム・ブロックは `:名前:` で絵文字（ゲームの画像）として表示できる
  - 名前は Material の ID の小文字（`DIAMOND_SWORD` → `:diamond_sword:`、Kotlin では `":${material.key.key}:"`）
  - アイテムやブロックの名前の前に付ける（例: `| :diamond_sword: ダイヤの剣 | 100 |`、`:diamond: ×3`）。見出しには付けない
  - 使える名前は `GET {{WIKI_URL}}/api/emoji` の `names` で確かめる（`ready` が false なら画像の準備中）。一覧にない名前は文字のまま表示されるので書かない
  - チェスト・盾・看板・頭など、ゲームが特別な方法で描くものは絵文字にならない
- `#contents` だけの行 → そこに見出しの目次が入る
- `#region` または `#region(タイトル)` から `#endregion` まで → 折りたたみ（それぞれ単独の行に書く）
- 見出しは `##`（大）、`###`（中）、`####`（小）を使う

## 作業の決まり

- 既存のページを直すときは、先に GET で今の本文を読んでから、全文を PUT で送る（PUT は丸ごと置き換え）
- `_` で始まるページは特別なページ。`_menu` は左の記事メニューで、atwiki から取り込む設定が有効なときは書き換えても上書きされる
- プラグインが自動で作っているページは手で直さない（次の自動更新で消える）
- ページを消す前に、依頼者に確認する
- 管理者向けの情報は、依頼者が「載せる」と答えたときだけ書く
- パスワード・トークン・API キー・DB の接続先・サーバー内部のパスやアドレスは、どのページにも書かない

## プラグインに組み込む場合

同じ Paper サーバーで動くプラグインから、PlugWiki のページを自動で作ったり更新したりする方法です。

### 1. API の jar を取得して参照する

`{{WIKI_URL}}/download/plugwiki-api.jar` をダウンロードし、プラグインのプロジェクトの `libs/plugwiki-api.jar` に保存する。動いている Wiki と同じバージョンの jar が手に入る。

```
// build.gradle.kts
dependencies {
    compileOnly(files("libs/plugwiki-api.jar")) // 実体はサーバー上の PlugWiki にあるので同梱しない
}
```

### 2. 依存を宣言する

paper-plugin.yml の場合:

```
dependencies:
  server:
    PlugWiki:
      load: BEFORE
      required: false     # PlugWiki が無くても動くようにする
      join-classpath: true
```

plugin.yml の場合: `softdepend: [PlugWiki]`。PlugWiki は paper-plugin 形式なので、plugin.yml 形式のプラグインから `PlugWikiApi` のクラスが見えない場合がある。そのときは HTTP API（上の「API」の節）を Java の HttpClient から呼ぶ方法に切り替える。

### 3. コード

```
import com.eastcompany.eastsub.plugWiki.api.PlugWikiApi

fun updateWiki() {
    val wiki = server.servicesManager.load(PlugWikiApi::class.java) ?: return // PlugWiki が無ければ何もしない
    val md = buildString {
        appendLine("# アドミンショップ")
        appendLine()
        appendLine("| アイテム | 価格 |")
        appendLine("|:--|--:|")
        // :diamond_sword: のように Material の ID を書くと、ゲームの画像が絵文字で出る
        items.forEach { appendLine("| :${it.material.key.key}: ${it.name} | ${it.price} |") }
    }
    server.scheduler.runTaskAsynchronously(plugin, Runnable { wiki.putPage("ショップ/アドミン", md) })
}
```

| メソッド | 動き |
|:--|:--|
| `putPage(ページ名, 本文)` | 作成、または丸ごと上書き（ページ名が不正なら IllegalArgumentException） |
| `getPage(ページ名)` | 今の本文（無ければ null） |
| `deletePage(ページ名)` | 削除 |
| `listPages()` | ページ一覧（`path` / `title` / `lastModified`） |
| `pageUrl(ページ名)` | ページの URL（ゲーム内でクリックできるリンクを出すときに） |
| `putFile(ファイル名, バイト列)` | 画像を保存（png / jpg / gif / webp。不正なら IllegalArgumentException） |
| `deleteFile(ファイル名)` | 画像を削除 |
| `listFiles()` | 画像の一覧 |
| `fileUrl(ファイル名)` | 画像の URL |

### 組み込むときの決まり

- PlugWiki が入っていないサーバーでも、プラグインが普通に動くようにする（`load` が null なら何もしない）
- 自動で作るページは、プラグイン専用の階層に置く（例: `ショップ/アドミン`）。人が手で書くページは上書きしない
- ページ名の頭（`サッカー` の部分）はプラグインの設定（例: config.yml の `wiki-root`）から取り、ページ同士のリンク（`[[操作方法>$root/操作方法]]`）や画像のパスもそれで組み立てる。設定を変えるだけで置き場所を移せるようにする
- 送るたびにページ全体を作り直す（PUT / putPage は丸ごと置き換え）
- 送るタイミングは、データが変わったとき・プラグインの起動時・reload 時。ティックごとなど頻繁には送らない
- ページの本文は「書き方の決まり」の節に従う

## 変更履歴を自動で載せる場合

プラグインに変更履歴のファイルを同梱し、サーバー起動時に Wiki のページへ送ります。プラグインを更新してサーバーを再起動すれば、Wiki の更新履歴も新しくなります。

### 1. ファイルを作る

`src/main/resources/wiki-changelog.md`（jar に同梱される場所）に、次の形で書く。新しいものを上に書く。

```
# サッカー 更新履歴

## 1.2.0（2026-12-15）

- 試合の時間を config.yml で変えられるようにした
- ゴール直後にボールが消えることがあったのを直した

## 1.1.0（2026-11-03）

- :diamond: ランキングのページを追加した
```

- 見出しは `## バージョン（日付）`。バージョンは plugin.yml / paper-plugin.yml の `version` と合わせる
- プレイヤーから見て何が変わったかを書く。クラス名や内部の作りの話は書かない
- 手順 2 で管理者向けの情報を「載せない」と答えた場合は、管理者だけに関わる変更も書かない
- パスワード・トークン・サーバー内部のパスなどは書かない

### 2. 起動時に送る

```
fun pushChangelog() {
    val wiki = server.servicesManager.load(PlugWikiApi::class.java) ?: return
    val text = getResource("wiki-changelog.md")?.use { String(it.readBytes(), Charsets.UTF_8) } ?: return
    // 中身が前回と同じなら PlugWiki は書き込まない（ページの更新日時も変わらない）
    server.scheduler.runTaskAsynchronously(plugin, Runnable { wiki.putPage("$root/更新履歴", text) })
}
```

`onEnable` で呼ぶ（PlugWiki が後から読み込まれる場合に備え、`runTask` で 1 ティック遅らせてから呼ぶとよい）。`$root` は「組み込むときの決まり」のとおり設定から取る。

### 3. 変更するたびに追記する（あなた（AI）の決まり）

- このプラグインのコードを変更したら、同じ作業の中で `wiki-changelog.md` に追記する。プレイヤーから見て変わらない変更（内部の整理など）は書かなくてよい
- バージョンを上げていない変更は、先頭に `## 次のバージョン（未リリース）` を作ってそこに書き、バージョンを上げたときに見出しを付け替える
- この決まりを次のセッションでも守れるように、プロジェクトの CLAUDE.md（無ければ作る。AGENTS.md などを使っているならそちら）に次の 1 行を足すことを依頼者に提案し、OK なら足す：
  `プラグインを変更したら src/main/resources/wiki-changelog.md に追記する（PlugWiki の更新履歴ページになる）`

## 今あるページ

{{PAGES}}
