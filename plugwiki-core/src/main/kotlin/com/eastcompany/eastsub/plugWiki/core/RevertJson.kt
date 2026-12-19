package com.eastcompany.eastsub.plugWiki.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** まとめて戻した結果を、中継モードのサーバーとやり取りする形 */
internal object RevertJson {
    fun encode(r: PlugWikiCore.RevertResult): JsonObject = buildJsonObject {
        put("ok", r.ok)
        put("message", r.message)
        putJsonArray("items") {
            r.items.forEach { i ->
                addJsonObject {
                    put("path", i.path)
                    put("action", i.action.name)
                    put("reason", i.reason)
                }
            }
        }
    }

    fun decode(o: JsonObject): PlugWikiCore.RevertResult = PlugWikiCore.RevertResult(
        ok = o["ok"]!!.jsonPrimitive.content.toBoolean(),
        message = o["message"]!!.jsonPrimitive.content,
        items = o["items"]?.jsonArray?.map { e ->
            val x = e.jsonObject
            PlugWikiCore.RevertItem(
                x["path"]!!.jsonPrimitive.content,
                PlugWikiCore.RevertAction.valueOf(x["action"]!!.jsonPrimitive.content),
                x["reason"]!!.jsonPrimitive.content,
            )
        }.orEmpty(),
    )

    /** ゲーム内に出す文（1 行目がまとめ、続けてページごと。多ければ省く） */
    fun lines(r: PlugWikiCore.RevertResult, max: Int = 15): List<String> = buildList {
        add(r.message)
        val mark = mapOf(PlugWikiCore.RevertAction.RESTORE to "↩ 戻す", PlugWikiCore.RevertAction.DELETE to "✖ 消す", PlugWikiCore.RevertAction.SKIP to "― そのまま")
        r.items.take(max).forEach { add(" ${mark[it.action]}: ${it.path} … ${it.reason}") }
        if (r.items.size > max) add(" …ほか ${r.items.size - max} ページ")
    }
}
