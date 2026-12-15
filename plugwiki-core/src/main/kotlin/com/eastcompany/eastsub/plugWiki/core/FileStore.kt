package com.eastcompany.eastsub.plugWiki.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes

/**
 * ページに貼る画像を保存する。`サッカー/ball.png` → `<root>/サッカー/ball.png`、URL は `/files/サッカー/ball.png`。
 * 受け付けるのは png / jpg / gif / webp だけで、拡張子と中身が一致しているかも確かめる。
 * SVG はスクリプトを含められるので受け付けない。
 */
class FileStore(root: Path, private val maxBytes: Long) {
    val root: Path = root.toAbsolutePath().normalize()
    private val writeLock = Any()

    init {
        root.createDirectories()
    }

    data class StoredFile(val path: String, val size: Long)

    /** 正規化したファイル名を返す。不正（階層・拡張子）なら null */
    fun normalize(raw: String): String? {
        val path = PagePaths.normalize(raw) ?: return null
        return path.takeIf { typeOf(it) != null }
    }

    fun read(path: String): ByteArray? = fileFor(path)?.takeIf { it.isRegularFile() }?.readBytes()

    /**
     * @throws IllegalArgumentException ファイル名・形式・サイズが不正なとき（メッセージは利用者向け）
     */
    fun write(path: String, data: ByteArray) {
        val type = typeOf(path) ?: throw IllegalArgumentException("使えないファイル名です（png / jpg / gif / webp だけ）: $path")
        require(data.size <= maxBytes) { "ファイルが大きすぎます（上限 ${maxBytes / 1024 / 1024} MB）" }
        require(type.matches(data)) { "ファイルの中身が ${type.extensions.first()} ではありません: $path" }
        val target = fileFor(path) ?: throw IllegalArgumentException("不正なファイル名です: $path")
        synchronized(writeLock) {
            target.parent.createDirectories()
            val tmp = Files.createTempFile(target.parent, ".plugwiki-", ".tmp")
            try {
                Files.write(tmp, data)
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }
    }

    fun delete(path: String): Boolean = synchronized(writeLock) {
        fileFor(path)?.let { Files.deleteIfExists(it) } ?: false
    }

    fun list(): List<StoredFile> {
        if (!Files.isDirectory(root)) return emptyList()
        return Files.walk(root).use { stream ->
            stream.filter { it.isRegularFile() && typeOfExtension(it.extension) != null }
                .toList()
                .mapNotNull { f ->
                    normalize(root.relativize(f).invariantSeparatorsPathString)?.let { StoredFile(it, f.fileSize()) }
                }
                .sortedBy { it.path }
        }
    }

    private fun fileFor(path: String): Path? {
        val normalized = normalize(path) ?: return null
        val file = root.resolve(normalized).normalize()
        return file.takeIf { it.startsWith(root) }
    }

    enum class ImageType(val contentType: String, vararg val extensions: String) {
        PNG("image/png", "png"),
        JPEG("image/jpeg", "jpg", "jpeg"),
        GIF("image/gif", "gif"),
        WEBP("image/webp", "webp");

        /** 先頭のバイト列（マジックナンバー）で形式を確かめる */
        fun matches(d: ByteArray): Boolean = when (this) {
            PNG -> d.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
            JPEG -> d.startsWith(0xFF, 0xD8, 0xFF)
            GIF -> d.startsWith(0x47, 0x49, 0x46, 0x38) // "GIF8"
            WEBP -> d.size >= 12 && d.startsWith(0x52, 0x49, 0x46, 0x46) && // "RIFF"
                d[8] == 0x57.toByte() && d[9] == 0x45.toByte() && d[10] == 0x42.toByte() && d[11] == 0x50.toByte() // "WEBP"
        }

        private fun ByteArray.startsWith(vararg bytes: Int): Boolean =
            size >= bytes.size && bytes.indices.all { this[it] == bytes[it].toByte() }
    }

    companion object {
        fun typeOf(path: String): ImageType? = typeOfExtension(path.substringAfterLast('.', ""))

        private fun typeOfExtension(ext: String): ImageType? =
            ImageType.entries.firstOrNull { ext.lowercase() in it.extensions }
    }
}
