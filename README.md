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
relay-url: "https://wiki.example.com"   # メインと同じマシンなら "http://localhost:8080"
public-url: "https://wiki.example.com"  # ゲーム内に出すリンク（空なら relay-url）
api-key: "メインの api-key"
```

メインに届かない間の書き込みは覚えておき、`relay-retry-seconds` ごとに送り直します（同じページは最新の内容だけ。サーバーを止めると送信待ちは消えます）。

同じプラグインをメインと中継サーバーの両方に入れたときは、**メインのサーバーのプラグインが書いたページが優先**されます。中継から同じページが届いても反映しません（削除も見送ります）。メインのプラグインが書いたかどうかは起動している間だけ覚えるので、メインからプラグインを外したら、再起動すれば中継から書けるようになります。メインに入っていないプラグインのページは、これまでどおり最後に送ったサーバーのものになります。API キーで直接書き込んだもの（中継を通さないもの）は対象外です。

## ページの編集

Web で編集するには、まずマイクラで `/wiki edit`（プロキシでは `/vwiki edit`）を実行し、チャットに出たリンクを開きます。そのブラウザーでは 7 日間（`edit-session-days` で変えられる）、各ページの「編集」から書いて「保存」すると、すぐにその人の名前でページに反映されます（荒らし対策。編集記録にマイクラの名前が残ります）。

- リンクのトークンは推測できない長さで、10 分以内に 1 回だけ使え、開くとすぐ使い切ってクッキーに置き換えます。トークンの入った URL は履歴に残らないよう、すぐ別の URL に移ります
- 許可はサーバーを再起動しても続きます（`pages/.plugwiki/sessions.json`。許可の値そのものではなく、ハッシュだけを保存するので、ファイルを見られてもなりすましには使えません）
- 共用の PC などでは、`/session` の「このブラウザーの許可をやめる」で消せます。管理者は `/plugwiki logout <プレイヤー>` で、その人の許可をすべてやめられます
- 許可の無いブラウザーでも編集画面を開いて書けますが、保存はできません（書いた本文は消えません）
- 書いている間にほかの人が同じページを保存していたら、上書きせずに止めます

| ページの種類 | 編集 | プラグインが送ってきたとき |
|:--|:--|:--|
| プラグインの説明ページ（`wiki/*.md` を `publishResources` で送ったもの） | できる | 人の編集があれば上書きしない（新しい版は取っておく）。`<!-- plugwiki: <人の編集の日時> の人の編集まで取り込み済み -->` の印がある版（または人の編集と同じ内容）が届いたら、それを反映する |
| リアルタイムのページ（`putPage` で送ったもの） | できない | いつも上書き |
| 人が作ったページ | できる | — |

編集画面は左が本文、右がプレビューです。許可のあるブラウザーでは、画像を本文にコピー＆ペースト（またはドラッグ）で貼れます。貼った画像はプレイヤーの名前で一時置き場に入り、保存するまでは許可のある人にしか見えません。保存しなければ 1 日で消えます。大きい画像はブラウザー側で縮小してから送り、1 人 1 時間 60 枚・一時置き場は 1 人 20 枚までに抑えます。一時置き場の場所は `image-inbox-dir` で変えられます（容量に余裕のある HDD がおすすめ）。

予備として、マイクラで `/plugwiki image <名前> <URL>`（imgur などの https の直リンク）を実行して一時置き場（プレイヤーごとのフォルダ、24 時間で消える）に入れ、編集画面の「画像を貼る」（本文の右クリックでも出る）からプレイヤーごとの一覧で選んで貼ります。プレビューの画像を左右にドラッグすると、大きさ（`![説明|200](...)`）が変わります。保存すると、使った画像が `/files/<ページ名>/<名前>.png` に保存されます。サーバーは URL から画像を取るので、https・公開アドレスだけを受け付けます（localhost や LAN には取りに行きません）。

ページの「編集記録」で、誰がいつ編集したかを見られます。AI は `GET /api/human-edits?root=<階層>` で人の編集を見つけ、プラグインの `wiki/*.md` に取り込みます（指示書に手順があります）。

## Minecraft の絵文字

本文に `:diamond:` のように書くと、Minecraft のアイテム・ブロックの画像が文字の大きさで表示されます（名前は Material の ID の小文字）。使える名前は `/emoji` で一覧できます。

画像はリポジトリには含めません。初回起動時に Mojang の公式配布元からサーバーと同じバージョンのクライアント jar を取得し、`item` と `block` の画像だけを `plugins/PlugWiki/textures/<バージョン>/` に取り出します（jar は消します）。取得は裏で行うので起動は遅くならず、2 回目以降はダウンロードしません。`config.yml` の `mc-emoji: false` で無効にできます。

### リソースパックのアイテム

サーバーのリソースパックにあるアイテム（`assets/<名前空間>/items/<ID>.json`、`item_model` で使うもの）も絵文字にできます。書き方は `:名前空間.ID:` です（`casino:chips/red` → `:casino.chips.red:`）。
見た目を `custom_model_data` の文字で分けているアイテムは、分けた先ごとに `:名前空間.ID.文字:` でも使えます（名札の `app_chat` → `:minecraft.name_tag.app_chat:`）。ゲームのアイテムを上書きしたものでも使えます。

- `plugins/PlugWiki/resourcepacks` と `plugins/PlugWiki/addon` に入れた **`.zip`** を読みます（展開したフォルダは読みません）。フォルダが無ければ作ります。読む場所は `config.yml` の `resource-pack-dirs` で変えられます（上が優先。`[]` で無効）
- `resourcepacks` は、シンボリックリンクでサーバーのリソースパックの zip がある場所につないでも構いません
- PlugWiki は zip を**読むだけ**で、何も書き込みません。描いた絵は `plugins/PlugWiki/pack-emoji/` に保存します
- 起動時に裏で名前の一覧を作り、全部の絵を用意します（Web サーバーの起動は待たせません）。描いた絵は保存して次からはそれを使うので、2 回目からはほとんど時間がかかりません。パックが変わったとき（ファイルの大きさや更新日時が変わったとき）だけ描き直します
- 用意が済むと、全部の絵文字を名前空間ごとに表で並べたページ「リソースパックの絵文字」を自動で作ります（パックが変わると作り直します。編集はできません）。描けなかったアイテムもそのページの最後に並びます
- 複数のモデルを重ねるもの（`composite`）は重ねて描き、条件で変わるもの（`select` など）はインベントリでの見た目かふだんの見た目を描きます
- 立体のモデル（`elements`）は、インベントリと同じ向き（`display.gui`）で描きます
- `minecraft` の名前空間のアイテムはゲームの絵文字のまま（パックで変えない）です。古い形式（`custom_model_data` の `overrides`）には対応していません

```powershell
# 既にできた空の resourcepacks フォルダを消してから、zip のある場所につなぐ
New-Item -ItemType SymbolicLink -Path plugins\PlugWiki\resourcepacks -Target D:\server\resourcepacks
```

```sh
ln -s /srv/minecraft/resourcepacks plugins/PlugWiki/resourcepacks
```

## インベントリ（GUI）

```` ```inventory ```` のブロックで、チェスト（1〜6 段）・作業台・ホッパー・ディスペンサー／ドロッパー・醸造台・金床（名前の欄に文字を入れられる）の画面を、マイクラと同じ見た目で表示できます。マスの左上に番号を付け、GUI のすぐ下の番号付きリストに説明を書くと、番号と説明が結び付きます。マスに `-> 画面` と書くと、押したときに別の GUI（またはページ）へ移るので、何枚も続くメニューも表せます（書き方は Wiki の「記法ガイド」）。画像は作らず HTML で描くので、軽く、どの大きさでもくっきり表示されます。

## 部品（`#part`）

プラグインが最新に保つ部分（GUI の絵、はじめの値・値段の表、画像など）を「部品」として送り、人が書くページに `#part(SmartChat/設定画面)` の 1 行で差し込めます。部品は Web では編集できず、いつもプラグインの内容になります。周りの文章は人が自由に直せるので、「事実は部品、文章は人」と分けられます。

- 部品のページ名は `<階層>/_parts/<名前>`（`_` を含むので一覧に出ず、Web では編集できない）。PlugWikiClient の `putPart(名前, 概要, 本文)` か、jar の `wiki/_parts/名前.md`（先頭に `---` / `summary: 概要` / `---`）で送る（どちらもいつも置き換える）
- 概要は必須の一言で、編集画面の右クリック →「＋ 入れる」→「🧩 部品…」の一覧に出る。一覧はプラグイン（ページ名の先頭の階層）ごとに自動で分ける
- `#part(名前)` だけなら、そのページから上の階層へ順に `_parts/名前` を探す。`#part(階層/名前)` なら `階層/_parts/名前`
- 差し込みは Markdown を読む前に行うので、部品の GUI のすぐ下にページ側で番号付きリストを書くと、番号の説明になる
- ページ一覧（`/list`）の下に、部品ごとに「使っているページ」を並べる。どのページからも使われていない部品は赤く出るので、すぐ気づける（編集画面の部品の窓にも、使っているページを出す）

## コマンド一覧・レシピ一覧

- **コマンド一覧**（`/commands`）: 各プラグインが `commands/プラグイン名/コマンド名` に作ったコマンドのページを、プラグインごとの表にまとめて自動で作ります。1 ページに `/shop` と `/shop ~` のサブコマンドをまとめ、長くなれば下に分けます（下に分けたページは一覧に出ません）。表には、ページのタイトル（コマンドの書き方）と、タイトルのすぐ下の 1 段落目（短い説明）が載ります。どのコマンドを載せ、どう説明するかはプラグインが決めます。PlugWikiClient なら jar の `wiki/commands/shop.md` に置くだけです
- **レシピ一覧**（`/recipes`、Paper のみ）: プラグインが足した作業台のレシピ（名前空間が `minecraft` 以外）を、作業台の GUI で並べたページを自動で作ります。独自モデル（`item_model`）のアイテムはリソースパックの絵文字で表示します。かまどなどのレシピとバニラのレシピは載せません。config.yml の `recipe-list: false` で止められます。中継モードでは、メインのサーバーのレシピが優先されます（メインが Velocity か `recipe-list: false` なら、最後に送った中継サーバーのもの）

## HTTP API

書き込みには `config.yml` の `api-key` が必要です（初回起動時に自動で作成されます）。

| メソッド | パス | 内容 |
|:--|:--|:--|
| GET | `/api/pages` | ページ一覧（JSON） |
| GET | `/api/pages/{ページ名}` | 本文（Markdown） |
| PUT | `/api/pages/{ページ名}` | 作成・上書き（本文を Markdown で送る）。作成は 201、上書きは 204 |
| DELETE | `/api/pages/{ページ名}` | 削除 |
| GET | `/api/files` | 画像の一覧（JSON） |
| GET | `/api/emoji` | 使える絵文字の名前（JSON: `ready` / `version` / `names`、リソースパックのアイテムは `packNames`） |
| PUT | `/api/files/{ファイル名}` | 画像を送る（png / jpg / gif / webp、1 枚 5 MB まで） |
| DELETE | `/api/files/{ファイル名}` | 画像を削除 |
| GET | `/download/PlugWiki.jar` | PlugWiki 本体の jar（Paper で動いているときだけ。連携するプラグインのテストサーバー用） |
| GET | `/download/PlugWikiClient.java` | 各プラグインにコピーする送信用のソース |
| GET | `/api/human-edits?root=<階層>` | 人が編集して、プラグインがまだ取り込んでいない説明ページ |
| GET | `/api/history/<ページ名>` | ページの編集記録 |
| GET | `/api/inbox` | 一時置き場の画像（`player` / `name` / `url` / `at`、新しい順） |
| POST | `/api/images` | 一時置き場に画像を入れる（要キー。JSON `name` / `url` / `by`。中継モードのサーバーが使う） |
| GET | `/api/ai-guide/version` | 指示書と PlugWikiClient.java の今の版（AI が手元の指示書が最新か確かめる） |
| GET | `/download/plugwiki-api.jar` | 他プラグイン用の API の jar |
| GET | `/ai` | AI に貼る案内文（コピーボタン付き）。AI はこの文に従って、下の全文を curl で取る |
| GET | `/ai-guide.md` | AI 向けの連携ガイドの全文（いつも最新。ブラウザでもそのまま読める） |
| GET | `/download/ai-guide.md` | 案内文＋取得できないとき用の現在版（URL を読めない AI に添付する） |

AI に貼る文には、Wiki に届かないとき用に GitHub の共通版（`raw.githubusercontent.com/a-server-dev/PlugWiki/<版>/plugwiki-core/src/main/resources/plugwiki/ai-guide.md`）も書かれます。リリース版の jar はタグ `v<version>`、開発版（`-SNAPSHOT`）は `master` を指すので、リリースするときは `gradle.properties` の `version` とタグを合わせてください。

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
| `/plugwiki edit`（`/plugwiki image` も同じ） | `plugwiki.edit`（初期値: 全員） | Web で編集できるようにするリンクを出す。開いたブラウザーでは 7 日間、保存がそのまま自分の名前で反映され、画像もコピー＆ペーストで貼れる |
| `/plugwiki image <名前> <URL>` | `plugwiki.edit`（初期値: 全員） | URL の画像を一時置き場に入れる（編集画面の「画像を貼る」で選べる） |
| `/plugwiki logout <プレイヤー>` | `plugwiki.admin` | その人の Web で編集する許可を、どのブラウザーの分もすべてやめる |
| `/plugwiki revert <プレイヤー> [時間] [confirm]` | `plugwiki.admin` | その人が Web で書いた編集（時間を省くと 24 時間以内）をまとめて戻す。`confirm` なしは、戻す・消す・そのままのページの一覧を見せるだけ |

荒らしにページを何枚も書き換えられたときは、`/plugwiki revert <プレイヤー>` で何が戻るかを確かめてから、`confirm` を付けて実行します。その人の後に誰も書いていないページは、その人が編集する前の版に戻ります。その人が作ったページは消えます。その人の後に別の人やプラグインが書き換えたページは戻さないので、編集記録から手で戻してください。戻した操作も編集記録に残ります。

Velocity 版では、バックエンドの Paper 版と区別するために `/vwiki`、`/vwiki status`、`/vwiki reload`、`/vwiki edit`、`/vwiki revert`、`/vwiki logout` などです（権限は同じ `plugwiki.admin`）。

## 公開するとき

- ポート 8080 を外部に開けるか、nginx や Cloudflare Tunnel を前に置いて HTTPS にしてください
- 外から見た URL を `public-url` に設定すると、`/plugwiki` や API が返すリンクがその URL になります
- `api-key` は他人に教えないでください
