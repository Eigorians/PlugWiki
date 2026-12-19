package com.eastcompany.eastsub.plugWiki.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** ページを誰が書いたか */
enum class Source(val id: String, val label: String) {
    /** プラグインに同梱した説明ページ（jar の wiki フォルダの .md）。人の編集があればそちらを優先する */
    RESOURCE("resource", "プラグイン（説明ページ）"),

    /** プラグインがデータから作るページ（ショップの中身など）。送るたびに丸ごと置き換わるので、Web では編集できない */
    LIVE("live", "プラグイン（自動更新）"),

    /** 人（Web で編集してゲーム内で反映した人、または API キーで書いた人） */
    HUMAN("human", "人"),
    ;

    companion object {
        fun of(id: String?): Source? = entries.firstOrNull { it.id == id }
    }
}

/**
 * ページごとの編集記録。
 *
 * @property kind プラグインのページなら RESOURCE か LIVE（人が作ったページは null）
 * @property hash 最後に記録した書き込みの中身（ファイルを手で直したかどうかを見分ける）
 * @property humanEdit プラグインの説明ページを人が編集し、プラグインがまだ取り込んでいないとき
 * @property pluginPending 人の編集を優先したため書き込まなかった、プラグインの新しい内容
 */
data class PageMeta(
    val kind: Source? = null,
    val hash: String? = null,
    val humanEdit: HumanEdit? = null,
    val pluginPending: String? = null,
    val history: List<HistoryEntry> = emptyList(),
) {
    data class HumanEdit(val by: String, val at: Instant)
    /** @property rev この時点の本文を保存した版の ID（[RevisionStore]。自動更新のページや、本文が変わらなかった行は null） */
    data class HistoryEntry(val at: Instant, val source: Source, val by: String?, val note: String, val rev: String? = null)
}

/**
 * 編集記録の保存先（`<pages>/.plugwiki/meta.json`）。ページの .md とは別に持つので、ページを手で置いても壊れない。
 */
class PageMetaStore(pagesRoot: Path) {
    private val file: Path = pagesRoot.toAbsolutePath().normalize().resolve(".plugwiki").resolve("meta.json")
    private val lock = Any()
    private val metas: MutableMap<String, PageMeta> = load()

    fun get(path: String): PageMeta? = synchronized(lock) { metas[path] }

    fun all(): Map<String, PageMeta> = synchronized(lock) { metas.toMap() }

    fun update(path: String, change: (PageMeta) -> PageMeta?) = synchronized(lock) {
        val next = change(metas[path] ?: PageMeta())
        if (next == null) metas.remove(path) else metas[path] = next.copy(history = next.history.takeLast(MAX_HISTORY))
        save()
    }

    fun remove(path: String) = synchronized(lock) {
        if (metas.remove(path) != null) save()
    }

    private fun load(): MutableMap<String, PageMeta> {
        if (!file.exists()) return mutableMapOf()
        return try {
            val root = Json.parseToJsonElement(file.readText()).jsonObject
            root.mapValuesTo(mutableMapOf()) { (_, v) -> fromJson(v.jsonObject) }
        } catch (_: Exception) {
            mutableMapOf()
        }
    }

    private fun save() {
        file.parent.createDirectories()
        val json = buildJsonObject { metas.toSortedMap().forEach { (path, m) -> put(path, toJson(m)) } }
        val tmp = Files.createTempFile(file.parent, ".meta-", ".tmp")
        try {
            tmp.writeText(json.toString())
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    companion object {
        const val MAX_HISTORY = 100

        /** 改行コードや末尾の空白の違いは同じ中身とみなす */
        fun normalize(text: String): String = text.removePrefix("\uFEFF").replace("\r\n", "\n").trimEnd()

        fun hash(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(normalize(text).toByteArray(Charsets.UTF_8))
                .take(12).joinToString("") { "%02x".format(it) }

        internal fun toJson(m: PageMeta): JsonObject = buildJsonObject {
            m.kind?.let { put("kind", it.id) }
            m.hash?.let { put("hash", it) }
            m.humanEdit?.let { h -> putJsonObject("humanEdit") { put("by", h.by); put("at", h.at.toString()) } }
            m.pluginPending?.let { put("pluginPending", it) }
            putJsonArray("history") {
                m.history.forEach { e ->
                    addJsonObject {
                        put("at", e.at.toString()); put("source", e.source.id); e.by?.let { put("by", it) }; put("note", e.note)
                        e.rev?.let { put("rev", it) }
                    }
                }
            }
        }

        private fun fromJson(o: JsonObject): PageMeta = PageMeta(
            kind = Source.of(o["kind"]?.jsonPrimitive?.content),
            hash = o["hash"]?.jsonPrimitive?.content,
            humanEdit = o["humanEdit"]?.jsonObject?.let {
                PageMeta.HumanEdit(it["by"]!!.jsonPrimitive.content, Instant.parse(it["at"]!!.jsonPrimitive.content))
            },
            pluginPending = o["pluginPending"]?.jsonPrimitive?.content,
            history = o["history"]?.jsonArray?.mapNotNull { e ->
                val h = e.jsonObject
                val source = Source.of(h["source"]?.jsonPrimitive?.content) ?: return@mapNotNull null
                PageMeta.HistoryEntry(
                    Instant.parse(h["at"]!!.jsonPrimitive.content), source,
                    h["by"]?.jsonPrimitive?.content, h["note"]?.jsonPrimitive?.content.orEmpty(),
                    h["rev"]?.jsonPrimitive?.content,
                )
            }.orEmpty(),
        )
    }
}
