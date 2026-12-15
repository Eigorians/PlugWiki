package com.eastcompany.eastsub.plugWiki.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AtwikiMenuSyncTest {
    private val html = """
        <html><body>
        <div id="menubar" class="atwiki-contents"><!--@@@@@--><h3 id="a">サーバー概要</h3>
        <div>
        <a href="//w.atwiki.jp/test/pages/10.html" title="はじめに (19d)">はじめに</a>
        <br />
        <a href="//w.atwiki.jp/test/pages/13.html">Q&amp;A</a>
        </div>
        <h3 id="b">建築物</h3>
        <div><a href="//w.atwiki.jp/test/pages/29.html">街&amp;建物紹介</a></div>
        <table class="atwiki_plugin_region"><tbody><tr>
          <td class="atwiki_plugin_region_button"><span>+</span></td><td>...</td>
          <td><div>┣<a href="//w.atwiki.jp/test/pages/23.html">アルファポリス</a><br>┗<a href="//w.atwiki.jp/test/?page=%E8%A1%972">街2</a></div></td>
        </tr></tbody></table>
        <br><br><div><a rel="nofollow" href="//w.atwiki.jp/test/pedit/2.html">※ここを編集</a></div>
        </div>
        </body></html>
    """.trimIndent()

    @Test
    fun convertsMenu() {
        val expected = """
            ### サーバー概要

            - [[はじめに>https://w.atwiki.jp/test/pages/10.html]]
            - [[Q&A>https://w.atwiki.jp/test/pages/13.html]]

            ### 建築物

            - [[街&建物紹介>https://w.atwiki.jp/test/pages/29.html]]

            #region
            - [[アルファポリス>https://w.atwiki.jp/test/pages/23.html]]
            - [[街2>https://w.atwiki.jp/test/?page=%E8%A1%972]]
            #endregion
        """.trimIndent() + "\n"
        assertEquals(expected, AtwikiMenuSync.convert(html, "https://w.atwiki.jp/test/pages/2.html"))
    }

    @Test
    fun noMenu() {
        assertNull(AtwikiMenuSync.convert("<html><body><p>x</p></body></html>", "https://example.com/"))
    }
}
