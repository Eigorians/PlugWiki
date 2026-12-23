package com.eastcompany.eastsub.plugWiki.core

/** テスト用: ゲーム内の /plugwiki login のリンクを開いたのと同じ許可を作り、Cookie ヘッダーの値を返す */
internal fun PlugWikiCore.sessionCookie(player: String = "Steve"): String =
    "${EditAccess.COOKIE}=" + editAccess.redeem(editAccess.issue(player))!!.first
