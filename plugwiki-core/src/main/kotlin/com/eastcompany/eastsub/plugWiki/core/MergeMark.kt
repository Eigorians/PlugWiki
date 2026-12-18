package com.eastcompany.eastsub.plugWiki.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 「この日時の人の編集まで取り込み済み」の印。プラグインの説明ページ（.md）の中に書く。
 *
 * ```
 * <!-- plugwiki: 2026-12-18T02:11:10Z の人の編集まで取り込み済み -->
 * ```
 *
 * 人が Wiki で編集した説明ページは、プラグインが送ってきても上書きしない。AI が人の編集を .md に取り込んだら、
 * API で受け取った編集の日時をこの印に書く。印の日時が最後の人の編集と同じか新しければ、取り込んだうえでの変更として反映する。
 * 日時はどちらもサーバーが記録したものなので、PC とサーバーの時計がずれていても関係ない。
 */
object MergeMark {
    private val PATTERN = Regex("""^[ \t]*<!--\s*plugwiki:\s*(\S+?)\s*(?:の人の編集まで取り込み済み)?\s*-->[ \t]*\r?\n?""", RegexOption.MULTILINE)
    private val DISPLAY = DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm:ss")

    /** 印を取り除いた本文と、印の日時（いくつかあれば一番新しいもの） */
    fun parse(text: String): Pair<String, Instant?> {
        var latest: Instant? = null
        val body = PATTERN.replace(text) { m ->
            runCatching { Instant.parse(m.groupValues[1]) }.getOrNull()?.let { t ->
                if (latest == null || t.isAfter(latest)) latest = t
            }
            ""
        }
        return body to latest?.let(::truncate)
    }

    /** AI が .md に書く印の行 */
    fun line(at: Instant): String = "<!-- plugwiki: ${truncate(at)} の人の編集まで取り込み済み -->"

    /** 秒より細かい部分は比べない（AI が書き写すときに落としても通るように） */
    fun truncate(t: Instant): Instant = t.truncatedTo(ChronoUnit.SECONDS)

    fun format(t: Instant): String = DISPLAY.format(t.atZone(ZoneId.systemDefault()))
}
