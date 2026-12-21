package com.eastcompany.eastsub.plugWiki.core

import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 同じページを複数のサーバーのプラグインが書いたら、優先度の大きいサーバーの内容を残す */
class RelayPriorityTest {
    private fun wiki(dir: java.nio.file.Path = Files.createTempDirectory("plugwiki-relay"), priority: Int = 0) = PlugWikiCore(
        WikiConfig(pagesDir = dir.resolve("pages"), apiKey = "key", port = 8080, host = "127.0.0.1", mcEmoji = false, serverId = "main", priority = priority),
        NOPLogger.NOP_LOGGER,
    )

    private fun relay(id: String, priority: Int = 0) = Owners.Writer(id, priority, local = false)

    @Test
    fun localPluginWinsOverRelayWithSamePriority() {
        val w = wiki()
        w.putPage("Shop/在庫", "# 在庫\nメイン")
        assertEquals(PlugWikiCore.WriteResult.KEPT_OTHER_SERVER, w.write("Shop/在庫", "# 在庫\n中継", Source.LIVE, null, writer = relay("lobby")))
        assertEquals("# 在庫\nメイン", w.getPage("Shop/在庫"))

        w.publishPage("Shop/説明", "# 説明\nメイン")
        assertEquals(PlugWikiCore.WriteResult.KEPT_OTHER_SERVER, w.write("Shop/説明", "# 説明\n中継", Source.RESOURCE, null, writer = relay("lobby")))
        assertEquals("# 説明\nメイン", w.getPage("Shop/説明"))

        // 中継からの削除も見送る
        assertFalse(w.deletePage("Shop/在庫", relay("lobby")))
        assertEquals("# 在庫\nメイン", w.getPage("Shop/在庫"))
    }

    @Test
    fun higherPriorityWinsAndSurvivesRestart() {
        val dir = Files.createTempDirectory("plugwiki-relay")
        val w = wiki(dir)
        // 優先度 5 の中継が書くと、優先度 0 のメインも、ほかの中継も上書きできない
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("recipes", "# レシピ\nsurvival", Source.LIVE, null, writer = relay("survival", 5)))
        w.putPage("recipes", "# レシピ\nメイン")
        assertEquals(PlugWikiCore.WriteResult.KEPT_OTHER_SERVER, w.write("recipes", "# レシピ\nlobby", Source.LIVE, null, writer = relay("lobby", 4)))
        assertEquals("# レシピ\nsurvival", w.getPage("recipes"))
        // 同じサーバーなら書き直せる
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("recipes", "# レシピ\nsurvival2", Source.LIVE, null, writer = relay("survival", 5)))
        // もっと大きいサーバーは上書きできる
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("recipes", "# レシピ\nevent", Source.LIVE, null, writer = relay("event", 9)))
        assertEquals(PlugWikiCore.WriteResult.KEPT_OTHER_SERVER, w.write("recipes", "# レシピ\nsurvival3", Source.LIVE, null, writer = relay("survival", 5)))

        // Wiki を起動し直しても覚えている
        val again = wiki(dir)
        assertEquals(PlugWikiCore.WriteResult.KEPT_OTHER_SERVER, again.write("recipes", "# レシピ\nlobby", Source.LIVE, null, writer = relay("lobby", 4)))
        assertEquals("# レシピ\nevent", again.getPage("recipes"))

        // 大きいサーバーが優先度を下げたら、前に書いたものも新しい優先度で比べる
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, again.write("その他", "# x", Source.LIVE, null, writer = relay("event", 0)))
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, again.write("recipes", "# レシピ\nlobby", Source.LIVE, null, writer = relay("lobby", 4)))
    }

    @Test
    fun deletingReleasesThePage() {
        val w = wiki()
        w.write("Arena/順位", "# 順位\n高", Source.LIVE, null, writer = relay("high", 3))
        assertFalse(w.deletePage("Arena/順位", relay("low", 1)), "低いサーバーは消せない")
        // 高いサーバーが消したら、低いサーバーが書ける
        assertTrue(w.deletePage("Arena/順位", relay("high", 3)))
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("Arena/順位", "# 順位\n低", Source.LIVE, null, writer = relay("low", 1)))
        // 人（Web や管理のコマンド）が消しても書けるようになる
        w.write("Arena/順位", "# 順位\n高", Source.LIVE, null, writer = relay("high", 3))
        assertTrue(w.deletePage("Arena/順位", null))
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("Arena/順位", "# 順位\n低", Source.LIVE, null, writer = relay("low", 1)))
    }

    @Test
    fun relaysWithSamePriorityLastWins() {
        val w = wiki()
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("Arena/順位", "# 順位\n中継1", Source.LIVE, null, writer = relay("a")))
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("Arena/順位", "# 順位\n中継2", Source.LIVE, null, writer = relay("b")))
        assertTrue(w.deletePage("Arena/順位", relay("a")))
    }

    @Test
    fun filesFollowPriority() {
        val w = wiki()
        val png = Base64PNG
        assertTrue(w.putFile("Shop/a.png", png, relay("high", 2)))
        assertFalse(w.putFile("Shop/a.png", png, relay("low", 1)))
        assertFalse(w.deleteFile("Shop/a.png", relay("low", 1)))
        assertTrue(w.deleteFile("Shop/a.png", relay("high", 2)))
        assertTrue(w.putFile("Shop/a.png", png, relay("low", 1)))
    }

    @Test
    fun humanApiWritesAreNotBlocked() {
        val w = wiki()
        w.putPage("Shop/在庫", "# 在庫\nメイン")
        // API キーで直接書いた人（中継の印なし）は対象外
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("Shop/在庫", "# 在庫\n人", Source.HUMAN, "API"))
    }

    private companion object {
        /** 1×1 の png */
        val Base64PNG: ByteArray = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==",
        )
    }
}
