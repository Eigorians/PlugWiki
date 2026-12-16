rootProject.name = "PlugWiki"

include(
    "plugwiki-api",        // 他プラグインが compileOnly で使う API（依存なし）
    "plugwiki-client",     // 各プラグインにコピーして使う送信用の 1 ファイル（PlugWikiClient.java）
    "plugwiki-core",       // プラットフォーム非依存の Wiki 本体（Web サーバー・ページ保存・描画）
    "plugwiki-paper",      // Paper プラグイン
    "plugwiki-velocity",   // Velocity プラグイン
    "plugwiki-standalone", // 単体起動（開発用・独自サーバー移行用）
)
