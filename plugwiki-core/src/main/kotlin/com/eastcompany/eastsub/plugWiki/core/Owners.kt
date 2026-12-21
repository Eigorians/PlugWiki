package com.eastcompany.eastsub.plugWiki.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/**
 * プラグインが書いたページとファイルを、どのサーバーが書いたか（優先度を比べるため）。
 *
 * - 同じページを複数のサーバーのプラグインが書くと、優先度（各サーバーの config.yml の `priority`）の高いサーバーの内容を残す
 * - 優先度が同じなら、Wiki のあるサーバーのプラグインが勝つ。中継のサーバーどうしなら、後から書いた方
 * - 高いサーバーが止まっていても、その内容は残る。高いサーバーのプラグインがページを消したとき（と、人が消したとき）だけ、低いサーバーが書ける
 * - サーバーが優先度を変えたら、次にそのサーバーから何か届いた時点で、前に書いたものにも新しい優先度を使う
 * - ファイルに保存するので、Wiki を起動し直しても覚えている
 */
internal class Owners(private val file: Path) {
    /** 書いたサーバー。[local] は Wiki のあるサーバーのプラグインか */
    data class Writer(val server: String, val priority: Int, val local: Boolean)

    /** `page:<ページ名>` / `file:<ファイル名>` → 書いたサーバー */
    private val owners = ConcurrentHashMap<String, Writer>()

    /** サーバー ID → 最後に名乗った優先度 */
    private val latest = ConcurrentHashMap<String, Int>()

    init {
        runCatching {
            if (Files.exists(file)) {
                val o = Json.parseToJsonElement(Files.readString(file)).jsonObject
                (o["owners"] as? JsonObject)?.forEach { (k, v) ->
                    val w = v.jsonObject
                    val server = w["server"]?.jsonPrimitive?.content ?: return@forEach
                    owners[k] = Writer(server, w["priority"]?.jsonPrimitive?.intOrNull ?: 0, w["local"]?.jsonPrimitive?.booleanOrNull ?: false)
                }
                (o["latest"] as? JsonObject)?.forEach { (k, v) -> v.jsonPrimitive.intOrNull?.let { latest[k] = it } }
            }
        }
    }

    /** [w] が [key] を書けないなら、先に書いた（優先する）サーバー。書けるなら null */
    @Synchronized
    fun blocker(key: String, w: Writer): Writer? {
        if (latest.put(w.server, w.priority) != w.priority) save()
        val o = owners[key] ?: return null
        if (o.server == w.server && o.local == w.local) return null
        val p = latest[o.server] ?: o.priority
        return if (p > w.priority || (p == w.priority && o.local && !w.local)) o.copy(priority = p) else null
    }

    /** [w] が [key] を書いた */
    @Synchronized
    fun claim(key: String, w: Writer) {
        if (owners.put(key, w) != w) save()
    }

    /** [key] が消えた（次はどのサーバーでも書ける） */
    @Synchronized
    fun release(key: String) {
        if (owners.remove(key) != null) save()
    }

    fun owner(key: String): Writer? = owners[key]

    private fun save() {
        runCatching {
            val json = buildJsonObject {
                putJsonObject("owners") {
                    for ((k, w) in owners.entries.sortedBy { it.key }) putJsonObject(k) {
                        put("server", w.server)
                        put("priority", w.priority)
                        if (w.local) put("local", true)
                    }
                }
                putJsonObject("latest") { for ((k, p) in latest.entries.sortedBy { it.key }) put(k, p) }
            }
            file.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            val tmp = Files.createTempFile(file.toAbsolutePath().parent, ".owners-", ".tmp")
            Files.writeString(tmp, json.toString())
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    companion object {
        fun page(path: String) = "page:$path"
        fun file(path: String) = "file:$path"
    }
}
