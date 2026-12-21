package com.eastcompany.eastsub.plugWiki.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.Logger
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Web の編集画面で貼った画像（名前が「画像-」で始まるファイル）のうち、どのページでも使われていないものを、[keep]（1 日）たってから消す。
 *
 * - 使われているかは、今のページの本文に `/files/<その画像>` があるかで見る（編集記録の古い版は見ない。古い版に戻すと、その画像は出ない）
 * - プラグインが送った画像やゲームから入れた画像（「画像-」で始まらない名前）は消さない
 * - 「使われなくなった時刻」は pages/.plugwiki/unused-images.json に覚えておく（起動し直しても、1 日の数え直しにならない）
 * - 1 時間ごとに見る。使われ直したら、数えるのをやめる
 */
internal class UnusedImages(
    private val files: () -> FileStore,
    /** 今のページの本文をすべて */
    private val pageTexts: () -> Sequence<String>,
    pagesRoot: Path,
    private val log: Logger,
    private val keep: Duration = Duration.ofDays(1),
) {
    private val stateFile: Path = pagesRoot.toAbsolutePath().normalize().resolve(".plugwiki").resolve("unused-images.json")
    private val lock = Any()
    private var executor: ScheduledExecutorService? = null

    fun start() {
        stop()
        executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "PlugWiki-unused-images").apply { isDaemon = true } }
            .also { it.scheduleWithFixedDelay({ runCatching { sweep() }.onFailure { e -> log.warn("使われていない画像を片付けられませんでした", e) } }, 5, 60, TimeUnit.MINUTES) }
    }

    fun stop() {
        executor?.shutdownNow()
        executor = null
    }

    /** 1 回片付ける。消した画像のパスを返す */
    fun sweep(now: Instant = Instant.now()): List<String> = synchronized(lock) {
        val store = files()
        val pasted = store.list().map { it.path }.filter(::isPasted)
        val since = load()
        if (pasted.isEmpty()) {
            if (since.isNotEmpty()) save(emptyMap())
            return emptyList()
        }
        val used = referenced(pageTexts())
        val next = mutableMapOf<String, Instant>()
        val deleted = mutableListOf<String>()
        for (p in pasted) {
            if (p in used) continue
            val from = since[p] ?: now
            if (Duration.between(from, now) >= keep) {
                if (store.delete(p)) deleted += p
            } else {
                next[p] = from
            }
        }
        if (deleted.isNotEmpty()) log.info("どのページでも 1 日使われていなかった画像を {} 枚消しました: {}", deleted.size, deleted.joinToString(", "))
        if (next != since) save(next)
        deleted
    }

    private fun load(): Map<String, Instant> = runCatching {
        if (!Files.isRegularFile(stateFile)) return emptyMap()
        Json.parseToJsonElement(Files.readString(stateFile)).jsonObject.mapNotNull { (k, v) ->
            runCatching { k to Instant.parse(v.jsonPrimitive.content) }.getOrNull()
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun save(map: Map<String, Instant>) {
        runCatching {
            Files.createDirectories(stateFile.parent)
            val json = JsonObject(map.toSortedMap().mapValues { JsonPrimitive(it.value.toString()) })
            val tmp = stateFile.resolveSibling(stateFile.fileName.toString() + ".tmp")
            Files.writeString(tmp, json.toString())
            Files.move(tmp, stateFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }.onFailure { log.warn("{} に書けませんでした", stateFile, it) }
    }

    companion object {
        /** 編集画面で貼った画像の名前の頭 */
        const val PREFIX = "画像-"

        private val REF = Regex("""/files/([^)\s"'<>|]+)""")

        fun isPasted(path: String): Boolean = path.substringAfterLast('/').startsWith(PREFIX)

        /** 本文から、使っている /files/... のパス（デコードしたもの）を集める */
        fun referenced(texts: Sequence<String>): Set<String> {
            val out = HashSet<String>()
            for (text in texts) {
                if ("/files/" !in text) continue
                for (m in REF.findAll(text)) {
                    val raw = m.groupValues[1].substringBefore('?').substringBefore('#')
                    out += raw
                    out += runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), Charsets.UTF_8) }.getOrDefault(raw)
                }
            }
            return out
        }
    }
}
