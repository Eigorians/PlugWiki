package com.eastcompany.eastsub.plugWiki.core

import com.eastcompany.eastsub.plugWiki.api.DownloadEvent
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * プレイヤーに出した URL で zip が落とされた記録（メインの Wiki のメモリに、1 時間分だけ持つ）。
 * 中継モードのサーバーは、[since] で自分の分を問い合わせる。
 */
internal class DownloadEvents(private val keep: Duration = Duration.ofHours(1), private val max: Int = 10_000) {
    data class Entry(val seq: Long, val event: DownloadEvent)

    /** このプロセスの印。メインの Wiki が起動し直したら変わるので、中継は最初から読み直す */
    val epoch: String = UUID.randomUUID().toString()

    private val entries = ArrayDeque<Entry>()
    private var seq = 0L

    @Synchronized
    fun add(e: DownloadEvent): Entry {
        val entry = Entry(++seq, e)
        entries.addLast(entry)
        val oldest = Instant.now().minus(keep)
        while (entries.isNotEmpty() && (entries.size > max || entries.first().event.at.isBefore(oldest))) entries.removeFirst()
        return entry
    }

    /** [server] の分で、[after] より後のもの。次に渡す番号と一緒に返す */
    @Synchronized
    fun since(server: String, after: Long): Pair<Long, List<Entry>> =
        seq to entries.filter { it.seq > after && it.event.server == server }
}
