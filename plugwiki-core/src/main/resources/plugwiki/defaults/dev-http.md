# HTTP API

別のサーバー、Velocity、Discord Bot など、どこからでもページを作ったり直したりできます。

#contents

## 一覧

| やりたいこと | メソッド | URL | キー |
|:--|:--|:--|:--|
| ページ一覧を見る | GET | `/api/pages` | 不要 |
| ページの本文を読む | GET | `/api/pages/ページ名` | 不要 |
| ページを作る・上書きする | PUT | `/api/pages/ページ名` | 必要 |
| ページを消す | DELETE | `/api/pages/ページ名` | 必要 |
| 画像の一覧を見る | GET | `/api/files` | 不要 |
| 使える絵文字の名前を見る | GET | `/api/emoji` | 不要 |
| 画像を送る・上書きする | PUT | `/api/files/ファイル名` | 必要 |
| 画像を消す | DELETE | `/api/files/ファイル名` | 必要 |

- キーは `Authorization: Bearer <api-key>` ヘッダーで送ります。キーはサーバーの `plugins/PlugWiki/config.yml` の `api-key` です
- 本文は Markdown のテキストをそのまま送ります（`Content-Type: text/markdown; charset=utf-8`）
- ページ名は `/` で階層にできます（例: `shop/weapons`）。日本語のページ名は URL エンコードしてください
- 作成なら 201、上書きなら 204、キーが違えば 401 が返ります
- 一覧は JSON（`path` / `title` / `lastModified` / `url`）で返ります

## 画像

使えるのは png / jpg / gif / webp で、1 枚 5 MB までです（`config.yml` の `max-image-size-mb` で変えられます）。ファイルの中身をそのまま送ります。

```
curl -X PUT -H "Authorization: Bearer <api-key>" -H "Content-Type: image/png" --data-binary @ball.png http://localhost:8080/api/files/サッカー/ball.png
```

送った画像は、ページに `![説明](/files/サッカー/ball.png)` と書くと表示されます。サーバーの `plugins/PlugWiki/files` フォルダに直接置いても使えます。

## Kotlin / Java から

```
val client = java.net.http.HttpClient.newHttpClient()
val page = java.net.URLEncoder.encode("アドミンショップ", "UTF-8").replace("+", "%20")
val req = java.net.http.HttpRequest.newBuilder(java.net.URI("http://localhost:8080/api/pages/$page"))
    .header("Authorization", "Bearer $apiKey")
    .header("Content-Type", "text/markdown; charset=utf-8")
    .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(md))
    .build()
client.sendAsync(req, java.net.http.HttpResponse.BodyHandlers.discarding())
```

API キーは送る側のプラグインの設定ファイルに書いておきます。

## PowerShell から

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

## curl から

```
curl -X PUT -H "Authorization: Bearer <api-key>" -H "Content-Type: text/markdown; charset=utf-8" --data-binary @page.md http://localhost:8080/api/pages/shop
```

Windows の curl は、コマンドラインに直接書いた日本語を Shift_JIS で送ってしまいます。本文はファイルに保存して `--data-binary @ファイル` で送ってください。
