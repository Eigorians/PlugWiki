package com.eastcompany.eastsub.plugWiki.core

import org.slf4j.helpers.NOPLogger
import java.net.InetAddress
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 家の中から入っている人にだけ、local-url で URL を渡す */
class LocalUrlTest {
    @Test
    fun localAddresses() {
        for (a in listOf("127.0.0.1", "192.168.1.5", "10.0.0.2", "172.20.3.4", "::1", "fd12::1", "169.254.1.1")) {
            assertTrue(PlugWikiNode.isLocalAddress(InetAddress.getByName(a)), a)
        }
        for (a in listOf("8.8.8.8", "172.32.0.1", "2001:db8::1")) {
            assertFalse(PlugWikiNode.isLocalAddress(InetAddress.getByName(a)), a)
        }
        assertFalse(PlugWikiNode.isLocalAddress(null))
    }

    @Test
    fun swapsBaseOnlyForLocalPlayers() {
        val dir = Files.createTempDirectory("plugwiki-local")
        val node = PlugWikiNode(
            WikiConfig(
                mode = WikiConfig.Mode.RELAY, relayUrl = "http://127.0.0.1:1", apiKey = "k", pagesDir = dir.resolve("pages"),
                publicUrl = "http://wiki.example.com:8080/", localUrl = "http://192.168.1.10:8080/", serverId = "srv",
            ),
            NOPLogger.NOP_LOGGER,
        )
        val home = UUID.randomUUID()
        val away = UUID.randomUUID()
        node.isLocalPlayer = { it == home }
        val url = "http://wiki.example.com:8080/edit/x?t=1"
        assertEquals("http://192.168.1.10:8080/edit/x?t=1", node.urlFor(url, home))
        assertEquals(url, node.urlFor(url, away))
        assertEquals(url, node.urlFor(url, null))
        assertEquals("https://other/x", node.urlFor("https://other/x", home), "public-url で始まらない URL はそのまま")
        node.isLocalPlayer = { throw IllegalStateException() }
        assertEquals(url, node.urlFor(url, home), "見分けられなければそのまま")
    }
}
