# トップページ

PlugWiki へようこそ。

#contents

このページは `plugins/PlugWiki/pages/index.md` を編集すると変わります。

## はじめに

- ページの書き方は [[記法ガイド]] を見てください
- ショップの書き方の例は [[ショップのサンプル>サンプル/ショップ]] にあります
- 左のメニューは `_menu.md` で編集できます

## ページの増やし方

1. `pages` フォルダに `.md`（または `.txt`）ファイルを置く
2. プラグインや AI から API で送る

どちらもすぐにサイトへ反映されます。

## AI に編集を頼むとき（接続のしかた）

この節は、Claude などの AI にページの作成や更新を頼むときに、そのまま渡せるように書いています。

### AI に渡す情報

1. この Wiki の URL（例: `http://localhost:8080`）
2. API キー（サーバーの `plugins/PlugWiki/config.yml` にある `api-key` の値）
3. この節の内容

API キーは書き込みの権限そのものです。このページや公開の場所には書かないでください。AI には会話の中で直接伝えてください。

### API

| やりたいこと | メソッド | URL | キー |
|:--|:--|:--|:--|
| ページ一覧を見る | GET | `/api/pages` | 不要 |
| ページの本文を読む | GET | `/api/pages/ページ名` | 不要 |
| ページを作る・上書きする | PUT | `/api/pages/ページ名` | 必要 |
| ページを消す | DELETE | `/api/pages/ページ名` | 必要 |

- キーは `Authorization: Bearer <api-key>` ヘッダーで送ります
- 本文は Markdown のテキストをそのまま送ります（`Content-Type: text/markdown; charset=utf-8`）
- ページ名は `/` で階層にできます（例: `shop/weapons`）。日本語のページ名は URL エンコードしてください
- 作成なら 201、上書きなら 204 が返ります
- 一覧は JSON（`path` / `title` / `lastModified` / `url`）で返ります

### 例（PowerShell）

```
$wiki = "http://localhost:8080"
$key  = "<api-key>"
$page = [uri]::EscapeDataString("ショップ") # 階層があるときは区切りごとにエンコードして / でつなぐ
$body = @"
# ショップ

| アイテム | 価格 |
|:--|--:|
| 鉄の剣 | 120 |
"@
Invoke-RestMethod -Method Put -Uri "$wiki/api/pages/$page" `
  -Headers @{ Authorization = "Bearer $key" } `
  -ContentType "text/markdown; charset=utf-8" `
  -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

### 例（curl）

```
curl -X PUT -H "Authorization: Bearer <api-key>" -H "Content-Type: text/markdown; charset=utf-8" --data-binary @page.md http://localhost:8080/api/pages/shop
```

Windows の curl は、コマンドラインに直接書いた日本語を Shift_JIS で送ってしまいます。本文はファイルに保存して `--data-binary @ファイル` で送ってください。

### ページを書くときの決まり

- 1 行目の `# 見出し` がページのタイトルになる
- 本文は Markdown。表、太字、リスト、コードブロックが使える
- ページ同士のリンクは `[[ページ名]]` か `[[表示名>ページ名]]`、外部リンクは `[[表示名>https://...]]`
- `#contents` だけの行で目次、`#region` 〜 `#endregion` で折りたたみになる
- `_` で始まるページは特別なページ（`_menu` は左の記事メニュー）。atwiki からメニューを取り込む設定が有効なときは `_menu` を書き換えても上書きされる
- 既存のページを直すときは、先に GET で今の本文を読んでから、全文を PUT で送る（PUT は丸ごと置き換え）
