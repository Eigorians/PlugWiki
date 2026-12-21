# プラグインから使う

自分のプラグインから、PlugWiki にページを送る方法です。ショップのラインナップや座標など、ゲーム内のデータが変わったらすぐ Wiki に反映できます。

#contents

## しくみ

- プラグインは、同じサーバーにある PlugWiki にページを渡すだけです。API キーも Wiki の URL も要りません
- Wiki を置いていないサーバー（ロビーなど）では、そのサーバーの PlugWiki を **中継モード** にすれば、PlugWiki がメインの Wiki へ送ってくれます（下の「別のサーバーから送る」）
- プラグインのコードは、どちらの場合も同じです

## 1. PlugWikiClient.java をコピーする

[PlugWikiClient.java をダウンロード](/download/PlugWikiClient.java)

自分のプラグインのソースにコピーし、1 行目の `package` を置いた場所のパッケージに書き換えます。Kotlin のプラグインでも `src/main/java` に Java のファイルとして置けます。

- 依存の追加や jar の同梱は要りません
- plugin.yml / paper-plugin.yml のどちらのプラグインでも動きます
- PlugWiki が入っていないサーバーでは何もしません（エラーになりません）

読み込み順をそろえるため、依存だけ宣言しておきます。

```
# plugin.yml
softdepend: [PlugWiki]
```

```
# paper-plugin.yml
dependencies:
  server:
    PlugWiki:
      load: BEFORE
      required: false
```

## 2. 説明のページを同梱する

`src/main/resources/wiki/` に Markdown を置くと、サーバー起動時にまとめて送られます。

| ファイル | Wiki のページ |
|:--|:--|
| `wiki/index.md` | `root`（プラグインのトップページ） |
| `wiki/遊び方.md` | `root/遊び方` |
| `wiki/commands/shop.md` | `commands/root/shop`（[[コマンド一覧>commands]] に自動で載る） |
| `wiki/更新履歴.md` | `root/更新履歴` |
| `wiki/_parts/設定画面.md` | 部品 `root/_parts/設定画面`（ページに `#part(root/設定画面)` と書くと入る。Web では編集できず、いつもこの内容になる。先頭に `---` / `summary: 概要` / `---` の 3 行を書く） |
| `wiki/images/ball.png` | 画像 `root/images/ball.png` |

`root` はプラグインのページを置く階層（例: `ResourcePackFlow`）です。本文の `{{root}}` は root に置き換わるので、ページ同士のリンクは `[[遊び方>{{root}}/遊び方]]` と書きます。トップページに `#ls({{root}})` と書くと、全ページへのリンクが自動で並びます。

コマンドは 1 つにつき 1 ページ（`/shop` と `/shop ~` を 1 ページにまとめる）を `wiki/commands/` に置きます。1 行目のタイトル（`# /shop [sell | buy]`）と、そのすぐ下の 1 段落目（短い説明）が、[[コマンド一覧>commands]] の表に載ります。長くなるなら `wiki/commands/shop/sell.md` のように下に分けられます（下に分けたページは一覧には出ません）。

中身が前回と同じなら書き込まれないので、起動のたびに「最近更新されたページ」に出ることはありません。

## 3. コード

```
// onEnable
wiki = new PlugWikiClient(this, getConfig().getString("wiki-root", "ResourcePackFlow"));
wiki.publishResources();   // wiki/ のページと画像を送る
updateShopPage();          // リアルタイムのページの最初の内容

// ショップの中身を変えたとき・座標を設定したとき など
void updateShopPage() {
    StringBuilder md = new StringBuilder("# ショップ\n\n| アイテム | 価格 |\n|:--|--:|\n");
    for (ShopItem item : shop.items()) {
        md.append("| :").append(item.material().getKey().getKey()).append(": ")
          .append(item.name()).append(" | ").append(item.price()).append(" |\n");
    }
    wiki.putPage("ショップ", md.toString());   // root/ショップ。すぐ戻り、裏で送る
}

// onDisable
wiki.close();
```

## 使えるメソッド

| メソッド | 動き |
|:--|:--|
| `new PlugWikiClient(plugin, root)` | root はこのプラグインのページを置く階層 |
| `publishResources()` | jar の `wiki/` のページと画像を送る（起動時に 1 回） |
| `putPage(名前, 本文)` | ページを作る・丸ごと置き換える。名前は root からの相対名（`""` は root そのもの）。メインスレッドから呼んでよい |
| `deletePage(名前)` | ページを消す |
| `putPart(名前, 概要, 本文)` / `deletePart(名前)` | 部品（`root/_parts/名前`）を作る・置き換える・消す。値段の表など、ゲーム内のデータから作る部分に使う。概要（必須）は編集画面で部品を選ぶときに出る一言 |
| `putFile(名前, バイト列)` | 画像を送る（png / jpg / gif / webp） |
| `pageUrl(名前)` | ページの URL（PlugWiki が無ければ null） |
| `putDownload(ファイル名, zip のパス)` | zip（リソースパックなど）を PlugWiki に配ってもらう（PlugWiki 1.2.3 から）。ファイル名は `pack.zip` のように名前だけで、頭にプラグイン名が付く。裏で送り、`CompletableFuture<Download>` を返す（`sha1` が入る。PlugWiki が無ければ null）。古い PlugWiki や送れないときは失敗するので、自分で配る形に戻す |
| `downloadUrl(ファイル名, プレイヤーの UUID)` | プレイヤーに渡す一時的な URL（3 回・30 分まで。`downloadUrl(ファイル名, 回数, 期限, UUID)` でも。UUID を付けないと知らせが来ない）。PlugWiki は既定でこの URL でしか配らないので、`Download` の `url` ではなく、送るたびにこれを作って `setResourcePack` に渡す。チャットにリンクを出すときも同じ。通信しないのでメインスレッドでよい。PlugWiki が無い・古ければ null |
| `onDownloaded(e -> ...)` | プレイヤー用の URL で zip が落とされたら呼ばれる（`player`、`file`、落とした版の `sha1`、最後まで送れたか `completed`）。ブラウザーで落とした人もわかるので、パックを入れ替えたときに古い版の人へ知らせるのに使う。PlugWiki のスレッドから呼ばれる |
| `getDownload(ファイル名)` / `deleteDownload(ファイル名)` / `isDownloadAvailable()` | 配っている zip の情報（メインスレッドでは呼ばない）・配布をやめる・PlugWiki が配布に対応しているか |
| `getPage(名前)` | 今の本文（中継モードではネットワーク越しなので、メインスレッドでは呼ばない） |
| `isAvailable()` | 同じサーバーに PlugWiki があるか |
| `close()` | onDisable で呼ぶ |

## テストする

テストサーバーにも PlugWiki を入れます。設定を変えずに起動すると、テストサーバーの中に練習用の Wiki が `http://localhost:8080` で立ち上がり、プラグインが送ったページはそこに届きます。本番の Wiki は汚れません。

[PlugWiki.jar をダウンロード](/download/PlugWiki.jar)（この Wiki と同じ版。[GitHub のリリース](https://github.com/a-server-dev/PlugWiki/releases/latest) からも取れます）

## Minecraft の絵文字を使う

本文に `:名前:` と書くと、Minecraft のアイテム・ブロックの画像が表示されます。名前は Material の ID なので、`material.getKey().getKey()`（Kotlin では `material.key.key`）で組み立てられます。使える名前は [絵文字一覧](/emoji) で探せます。

## ゲーム内にリンクを出す

```
String url = wiki.pageUrl("ショップ");
if (url != null) {
    player.sendMessage(Component.text("ショップの一覧（Wiki）")
        .clickEvent(ClickEvent.openUrl(url)));
}
```

## 別のサーバーから送る（中継モード）

Wiki を置いていないサーバー（ロビー、ミニゲームなど）にも PlugWiki を入れて、`config.yml` を次のようにします。

```
mode: relay
relay-url: "https://wiki.example.com"   # メインの Wiki の public-url
api-key: "メインの Wiki の api-key"
```

そのサーバーのプラグインが送ったページは、PlugWiki がキーを付けてメインの Wiki へ送ります。メインが止まっている間の分は覚えておき、つながったら送り直します（同じページは最新の内容だけ）。`/plugwiki status` で送り先と送信待ちの件数を確かめられます。

## PlugWikiApi を直接使う場合

PlugWikiClient を使わずに、`PlugWikiApi` を ServicesManager から取って呼ぶこともできます（[plugwiki-api.jar](/download/plugwiki-api.jar) を `compileOnly` で参照）。ただし、plugin.yml 形式のプラグインから PlugWiki のクラスが見えない場合があるので、通常は PlugWikiClient をおすすめします。
