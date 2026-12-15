package com.eastcompany.eastsub.plugWiki.core

import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class PageStoreTest {
    @Test
    fun sameContentDoesNotTouchFile() {
        val store = PageStore(Files.createTempDirectory("plugwiki-store"))
        store.write("サッカー/更新履歴", "# 更新履歴\n")
        val file = store.find("サッカー/更新履歴")!!
        val old = FileTime.from(Instant.parse("2026-01-01T00:00:00Z"))
        Files.setLastModifiedTime(file, old)

        store.write("サッカー/更新履歴", "# 更新履歴\n") // 同じ中身（起動のたびに送られる）
        assertEquals(old, Files.getLastModifiedTime(file))

        store.write("サッカー/更新履歴", "# 更新履歴\n\n## 1.1.0\n")
        assertNotEquals(old, Files.getLastModifiedTime(store.find("サッカー/更新履歴")!!))
    }
}
