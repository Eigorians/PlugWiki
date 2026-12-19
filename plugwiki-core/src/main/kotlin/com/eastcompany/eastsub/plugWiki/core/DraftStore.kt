package com.eastcompany.eastsub.plugWiki.core

import java.security.SecureRandom
import java.time.Duration
import java.time.Instant

/**
 * Web で書いた下書き。ゲーム内で `/plugwiki apply <番号>` を実行した人の名前で反映される（荒らし対策）。
 * メモリにだけ置く（再起動すると消える）。期限と件数に上限を付けて、下書きを大量に作られても困らないようにする。
 */
class DraftStore(
    private val ttl: Duration = Duration.ofMinutes(30),
    private val maxTotal: Int = 200,
    private val maxPerClient: Int = 5,
) {
    data class Draft(
        val code: String,
        val path: String,
        val text: String,
        /** 書き始めたときのページの中身（null は新しいページ）。反映するまでに変わっていたら反映しない */
        val baseHash: String?,
        val createdAt: Instant,
        val client: String,
    ) {
        fun expiresAt(ttl: Duration): Instant = createdAt.plus(ttl)
    }

    private val drafts = LinkedHashMap<String, Draft>()
    private val random = SecureRandom()

    val ttlMinutes: Long get() = ttl.toMinutes()

    fun expiresAt(d: Draft): Instant = d.expiresAt(ttl)

    /** @throws IllegalStateException 下書きが多すぎるとき */
    @Synchronized
    fun create(path: String, text: String, baseHash: String?, client: String, now: Instant = Instant.now()): Draft {
        expire(now)
        // 同じ人が同じページを書き直したら、前の下書きは捨てる
        drafts.values.removeIf { it.client == client && it.path == path }
        check(drafts.values.count { it.client == client } < maxPerClient) {
            "下書きが多すぎます。反映するか、${ttl.toMinutes()} 分たってからもう一度試してください"
        }
        check(drafts.size < maxTotal) { "下書きが多すぎます。しばらくしてからもう一度試してください" }
        var code: String
        do code = (1..CODE_LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("") while (code in drafts)
        return Draft(code, path, text, baseHash, now, client).also { drafts[code] = it }
    }

    @Synchronized
    fun get(code: String, now: Instant = Instant.now()): Draft? {
        expire(now)
        return drafts[normalizeCode(code)]
    }

    /** 取り出して消す（同じ番号を同時に 2 回使っても、反映されるのは 1 回だけ） */
    @Synchronized
    fun take(code: String, now: Instant = Instant.now()): Draft? {
        expire(now)
        return drafts.remove(normalizeCode(code))
    }

    @Synchronized
    fun remove(code: String) {
        drafts.remove(normalizeCode(code))
    }

    private fun expire(now: Instant) {
        drafts.values.removeIf { it.expiresAt(ttl) <= now }
    }

    companion object {
        /** 読み間違えやすい文字（0 / O、1 / I / L）は使わない */
        private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        const val CODE_LENGTH = 6

        fun normalizeCode(code: String): String = code.trim().uppercase()
    }
}
