package com.eastcompany.eastsub.plugWiki.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * ページの前の版（本文）の保存先（`<pages>/.plugwiki/history/<ページ名>/<版の ID>.rev.gz`）。
 * 編集記録（[PageMeta.history]）の行から版の ID で引く。記録から消えた版のファイルは [prune] で消す。
 * 本文は gzip で圧縮して置く（文章なら数分の 1 になる）。前の版の PlugWiki が置いた、圧縮していない `.rev` もそのまま読める。
 */
class RevisionStore(pagesRoot: Path) {
    private val root: Path = pagesRoot.toAbsolutePath().normalize().resolve(".plugwiki").resolve("history")

    /** 本文を保存して、版の ID（`<ミリ秒>-<中身のハッシュ>`）を返す */
    fun save(path: String, text: String, at: Instant): String {
        val id = "${at.toEpochMilli()}-${PageMetaStore.hash(text)}"
        val file = fileFor(path, id, GZ) ?: throw IllegalArgumentException("不正なページ名です: $path")
        if (!file.exists() && fileFor(path, id, PLAIN)?.isRegularFile() != true) {
            file.parent.createDirectories()
            val tmp = Files.createTempFile(file.parent, ".rev-", ".tmp")
            try {
                GZIPOutputStream(Files.newOutputStream(tmp)).use { it.write(text.toByteArray(Charsets.UTF_8)) }
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }
        return id
    }

    fun read(path: String, id: String): String? {
        fileFor(path, id, GZ)?.takeIf { it.isRegularFile() }?.let { f ->
            return GZIPInputStream(Files.newInputStream(f)).use { String(it.readAllBytes(), Charsets.UTF_8) }
        }
        return fileFor(path, id, PLAIN)?.takeIf { it.isRegularFile() }?.let { String(Files.readAllBytes(it), Charsets.UTF_8) }
    }

    /** [keep] に無い版のファイルを消す */
    fun prune(path: String, keep: Set<String>) {
        val dir = dirFor(path) ?: return
        if (!dir.isDirectory()) return
        dir.listDirectoryEntries("*.rev*")
            .filter { it.name.endsWith(PLAIN) || it.name.endsWith(GZ) }
            .filter { it.name.removeSuffix(GZ).removeSuffix(PLAIN) !in keep }
            .forEach(Files::deleteIfExists)
    }

    /** ページを消したとき、そのページの版を全部消す（下の階層のページの版は残す） */
    fun removeAll(path: String) = prune(path, emptySet())

    private fun dirFor(path: String): Path? {
        val dir = root.resolve(path).normalize()
        return dir.takeIf { it.startsWith(root) && it != root }
    }

    private fun fileFor(path: String, id: String, ext: String): Path? {
        if (!ID.matches(id)) return null
        return dirFor(path)?.resolve(id + ext)
    }

    companion object {
        private val ID = Regex("""\d{1,15}-[0-9a-f]{24}""")
        private const val PLAIN = ".rev"
        private const val GZ = ".rev.gz"

        /** 版の ID から中身のハッシュを取り出す */
        fun hashOf(id: String): String = id.substringAfter('-')
    }
}

/** 2 つの本文の行ごとの違い（同じ・消した・足した） */
object LineDiff {
    enum class Kind { SAME, REMOVED, ADDED }
    data class Line(val kind: Kind, val text: String)

    /** 行数が多すぎて比べられないときは null（比べる量が行数の積で増えるため） */
    fun diff(old: String, new: String, maxCells: Long = 4_000_000): List<Line>? {
        val a = old.replace("\r\n", "\n").split('\n')
        val b = new.replace("\r\n", "\n").split('\n')
        // 前後の同じ行は先に除く
        var start = 0
        while (start < a.size && start < b.size && a[start] == b[start]) start++
        var endA = a.size
        var endB = b.size
        while (endA > start && endB > start && a[endA - 1] == b[endB - 1]) { endA--; endB-- }
        val n = endA - start
        val m = endB - start
        if (n.toLong() * m > maxCells) return null
        // 最長共通部分列の表
        val lcs = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            lcs[i][j] = if (a[start + i] == b[start + j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
        val out = ArrayList<Line>()
        for (k in 0 until start) out += Line(Kind.SAME, a[k])
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[start + i] == b[start + j] -> { out += Line(Kind.SAME, a[start + i]); i++; j++ }
                lcs[i + 1][j] >= lcs[i][j + 1] -> { out += Line(Kind.REMOVED, a[start + i]); i++ }
                else -> { out += Line(Kind.ADDED, b[start + j]); j++ }
            }
        }
        while (i < n) { out += Line(Kind.REMOVED, a[start + i]); i++ }
        while (j < m) { out += Line(Kind.ADDED, b[start + j]); j++ }
        for (k in endA until a.size) out += Line(Kind.SAME, a[k])
        return out
    }
}
