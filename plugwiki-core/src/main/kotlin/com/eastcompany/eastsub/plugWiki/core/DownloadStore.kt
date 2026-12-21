package com.eastcompany.eastsub.plugWiki.core

import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.isRegularFile

/**
 * 配布する zip の置き場（`/dl/<サーバー ID>/<プラグイン名>/<ファイル名>.zip` で配る）。
 * ここで扱う名前はいつも `サーバー ID/プラグイン名/ファイル名.zip` の 3 段。送ったサーバーとプラグインごとのフォルダーに分けて置く
 * （別のサーバーや別のプラグインの zip を上書きしないように）。プラグインが API で渡すのは下の 2 段で、サーバー ID は PlugWiki が付ける。
 * 書き込みは一時ファイルに写してから入れ替えるので、配っている途中のファイルが壊れたものになることはない。
 */
internal class DownloadStore(val dir: Path, private val maxBytes: Long) {
    data class Entry(val name: String, val sha1: String, val size: Long, val updatedAt: Instant)

    /** 名前 → 情報。ファイルの大きさと更新日時が同じ間は、SHA-1 を計算し直さない */
    private val cache = ConcurrentHashMap<String, Pair<Long, Entry>>()

    /**
     * [source] の中身を [name] として置く。
     * @throws IllegalArgumentException 名前が不正、zip でない、大きすぎるとき
     */
    @Synchronized
    fun put(name: String, source: InputStream): Entry {
        require(validName(name)) { NAME_RULE + ": " + name }
        val target = dir.resolve(name)
        Files.createDirectories(target.parent)
        val tmp = Files.createTempFile(target.parent, ".upload-", ".tmp")
        try {
            val md = MessageDigest.getInstance("SHA-1")
            val head = ByteArray(4)
            var total = 0L
            Files.newOutputStream(tmp).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = source.read(buf)
                    if (n < 0) break
                    if (total < 4) System.arraycopy(buf, 0, head, total.toInt(), minOf(n.toLong(), 4 - total).toInt())
                    total += n
                    require(total <= maxBytes) { "大きすぎます（上限 ${maxBytes / 1024 / 1024}MB）: $name" }
                    md.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
            }
            require(total >= 4 && isZipHeader(head)) { "zip ではありません: $name" }
            val sha1 = md.digest().toHex()
            // 同じ中身なら置き換えない（更新日時が変わると、リソースパックの絵文字を描き直すことになるため）
            get(name)?.let { if (it.sha1 == sha1 && it.size == total) return it }
            // Windows では、読んでいる途中のファイル（リソースパックの絵文字を作るために開いている zip など）は置き換えられないので、少し待ってやり直す
            var tries = 0
            while (true) {
                try {
                    try {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
                    }
                    break
                } catch (e: java.nio.file.FileSystemException) {
                    if (e is java.nio.file.NoSuchFileException || ++tries >= 50) throw e
                    Thread.sleep(100)
                }
            }
            val entry = Entry(name, sha1, total, Files.getLastModifiedTime(target).toInstant())
            cache[name] = stamp(target) to entry
            return entry
        } finally {
            Files.deleteIfExists(tmp)
            // 断ったときに、作ったばかりの空のフォルダーを残さない
            if (!Files.exists(target)) {
                removeIfEmpty(target.parent)
                removeIfEmpty(target.parent.parent)
            }
        }
    }

    private fun removeIfEmpty(folder: Path) {
        runCatching { Files.list(folder).use { s -> if (s.findAny().isEmpty) Files.delete(folder) } }
    }

    /** 置いてある zip のファイル。無い・名前が不正なら null */
    fun file(name: String): Path? = if (validName(name)) dir.resolve(name).takeIf { it.isRegularFile() } else null

    fun get(name: String): Entry? {
        val f = file(name) ?: return null
        val stamp = stamp(f)
        cache[name]?.let { (s, e) -> if (s == stamp) return e }
        val md = MessageDigest.getInstance("SHA-1")
        Files.newInputStream(f).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        val e = Entry(name, md.digest().toHex(), Files.size(f), Files.getLastModifiedTime(f).toInstant())
        cache[name] = stamp to e
        return e
    }

    fun list(): List<Entry> {
        if (!Files.isDirectory(dir)) return emptyList()
        fun children(p: Path): List<Path> = Files.list(p).use { s -> s.toList() }
        val names = children(dir).filter { Files.isDirectory(it) }.flatMap { server ->
            children(server).filter { Files.isDirectory(it) }.flatMap { plugin ->
                children(plugin).map { server.fileName.toString() + "/" + plugin.fileName.toString() + "/" + it.fileName.toString() }
            }
        }
        return names.filter(::validName).sorted().mapNotNull(::get)
    }

    @Synchronized
    fun delete(name: String): Boolean {
        val f = file(name) ?: return false
        cache.remove(name)
        // 読んでいる途中で消せないとき（Windows）は、少し待ってやり直す
        var tries = 0
        val deleted = run {
            while (true) {
                try {
                    return@run Files.deleteIfExists(f)
                } catch (e: java.nio.file.FileSystemException) {
                    if (++tries >= 50) throw e
                    Thread.sleep(100)
                }
            }
            @Suppress("UNREACHABLE_CODE") false
        }
        // プラグインのフォルダー、サーバーのフォルダーが空になったら消す
        removeIfEmpty(f.parent)
        removeIfEmpty(f.parent.parent)
        return deleted
    }

    /** 中身が変わったかを安く見分ける（大きさと更新日時） */
    private fun stamp(f: Path): Long = Files.size(f) * 31 + Files.getLastModifiedTime(f).toMillis()

    companion object {
        private val FOLDER = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
        private val FILE = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,99}\\.zip$")

        const val NAME_RULE = "使えない名前です（プラグイン名/ファイル名.zip の形。どちらも英数字と . _ - で、例: ResourcePackFlow/pack.zip）"

        const val SERVER_ID_RULE = "server-id は英数字と . _ - で、64 文字まで（例: lobby）"

        /** サーバー ID として使えるか */
        fun validServerId(id: String): Boolean = FOLDER.matches(id) && !id.contains("..")

        /** プラグインが API で渡す `プラグイン名/ファイル名.zip` の形か */
        fun validApiName(name: String): Boolean {
            val parts = name.split('/')
            return parts.size == 2 && FOLDER.matches(parts[0]) && FILE.matches(parts[1]) && !name.contains("..")
        }

        /** 置き場で使う `サーバー ID/プラグイン名/ファイル名.zip` の形か */
        fun validName(name: String): Boolean =
            validServerId(name.substringBefore('/')) && name.contains('/') && validApiName(name.substringAfter('/'))

        /** 配布の URL のパス（`?v=` に SHA-1 の頭を付け、中身が変わると URL も変わるようにする） */
        fun urlPath(name: String, sha1: String): String = "$PREFIX$name?v=${sha1.take(12)}"

        const val PREFIX = "/dl/"

        /** zip の先頭（ふつうの zip は PK\3\4、空の zip は PK\5\6） */
        private fun isZipHeader(h: ByteArray): Boolean =
            h[0] == 'P'.code.toByte() && h[1] == 'K'.code.toByte() &&
                ((h[2] == 3.toByte() && h[3] == 4.toByte()) || (h[2] == 5.toByte() && h[3] == 6.toByte()))

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
