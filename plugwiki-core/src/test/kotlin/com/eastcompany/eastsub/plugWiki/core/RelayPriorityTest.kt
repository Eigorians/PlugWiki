package com.eastcompany.eastsub.plugWiki.core

import org.slf4j.helpers.NOPLogger
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 同じプラグインがメインと中継サーバーの両方にあるとき、メインのプラグインの書き込みを優先する */
class RelayPriorityTest {
    private fun wiki() = PlugWikiCore(
        WikiConfig(pagesDir = Files.createTempDirectory("plugwiki-relay"), apiKey = "key", port = 8080, host = "127.0.0.1", mcEmoji = false),
        NOPLogger.NOP_LOGGER,
    )

    @Test
    fun localPluginWinsOverRelay() {
        val w = wiki()
        w.putPage("Shop/在庫", "# 在庫\nメイン")
        assertEquals(PlugWikiCore.WriteResult.KEPT_LOCAL_PLUGIN, w.write("Shop/在庫", "# 在庫\n中継", Source.LIVE, null, relay = true))
        assertEquals("# 在庫\nメイン", w.getPage("Shop/在庫"))

        w.publishPage("Shop/説明", "# 説明\nメイン")
        assertEquals(PlugWikiCore.WriteResult.KEPT_LOCAL_PLUGIN, w.write("Shop/説明", "# 説明\n中継", Source.RESOURCE, null, relay = true))
        assertEquals("# 説明\nメイン", w.getPage("Shop/説明"))

        // 中継からの削除も見送る
        assertFalse(w.deletePage("Shop/在庫", relay = true))
        assertEquals("# 在庫\nメイン", w.getPage("Shop/在庫"))
    }

    @Test
    fun relayWritesWhenMainPluginDoesNot() {
        val w = wiki()
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("Arena/順位", "# 順位\n中継1", Source.LIVE, null, relay = true))
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("Arena/順位", "# 順位\n中継2", Source.LIVE, null, relay = true))
        assertTrue(w.deletePage("Arena/順位", relay = true))

        // 中継が先に書いても、メインのプラグインが書けばそちらになり、以後は中継を見送る
        w.write("Arena/順位", "# 順位\n中継", Source.LIVE, null, relay = true)
        w.putPage("Arena/順位", "# 順位\nメイン")
        assertEquals(PlugWikiCore.WriteResult.KEPT_LOCAL_PLUGIN, w.write("Arena/順位", "# 順位\n中継", Source.LIVE, null, relay = true))
        assertEquals("# 順位\nメイン", w.getPage("Arena/順位"))
    }

    @Test
    fun humanApiWritesAreNotBlocked() {
        val w = wiki()
        w.putPage("Shop/在庫", "# 在庫\nメイン")
        // API キーで直接書いた人（中継の印なし）は対象外
        assertEquals(PlugWikiCore.WriteResult.WRITTEN, w.write("Shop/在庫", "# 在庫\n人", Source.HUMAN, "API"))
    }
}
