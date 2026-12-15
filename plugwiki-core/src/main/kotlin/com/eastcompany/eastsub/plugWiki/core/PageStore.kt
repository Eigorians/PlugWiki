package com.eastcompany.eastsub.plugWiki.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * ページをファイルとして保存する。`shop/weapons` → `<root>/shop/weapons.md`
 * 手で置いた `.txt` も読む（同名の .md があればそちらが優先）。
 * 呼び出し側でページ名を [PagePaths.normalize] 済みであること。
 */
class PageStore(root: Path) {
    val root: Path = root.toAbsolutePath().normalize()
    private val writeLock = Any()

    init {
        root.createDirectories()
    }

    data class StoredPage(val path: String, val file: Path, val lastModified: Instant)

    fun find(path: String): Path? = EXTENSIONS.map { fileFor(path, it) }.firstOrNull { it.isRegularFile() }

    fun read(path: String): String? = find(path)?.readText()?.removePrefix("﻿")

    fun lastModified(path: String): Instant? = find(path)?.getLastModifiedTime()?.toInstant()

    fun write(path: String, text: String): Unit = synchronized(writeLock) {
        val existing = find(path)
        // 中身が同じなら書き込まない（起動のたびに送るプラグインがあっても「最近更新されたページ」に出ないように）
        if (existing != null && read(path) == text.removePrefix("\uFEFF")) return
        val target = existing ?: fileFor(path, "md")
        target.parent.createDirectories()
        // 一時ファイルに書いてから置き換える（書きかけを読まれないように）
        val tmp = Files.createTempFile(target.parent, ".plugwiki-", ".tmp")
        try {
            tmp.writeText(text)
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    fun delete(path: String): Boolean = synchronized(writeLock) {
        find(path)?.let { Files.deleteIfExists(it) } ?: false
    }

    fun list(): List<StoredPage> {
        if (!Files.isDirectory(root)) return emptyList()
        return Files.walk(root).use { stream ->
            stream.filter { it.isRegularFile() && it.extension in EXTENSIONS }
                .toList()
                .mapNotNull { file ->
                    val rel = root.relativize(file).invariantSeparatorsPathString.substringBeforeLast('.')
                    PagePaths.normalize(rel)?.let { StoredPage(it, file, file.getLastModifiedTime().toInstant()) }
                }
                .sortedBy { EXTENSIONS.indexOf(it.file.extension) }
                .distinctBy { it.path }
        }
    }

    fun isEmpty(): Boolean = list().isEmpty()

    private fun fileFor(path: String, ext: String): Path {
        val file = root.resolve("$path.$ext").normalize()
        require(file.startsWith(root)) { "ページの保存先がフォルダの外です: $path" }
        return file
    }

    companion object {
        val EXTENSIONS = listOf("md", "txt")
    }
}
