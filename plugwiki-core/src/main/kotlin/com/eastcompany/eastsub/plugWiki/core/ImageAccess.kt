package com.eastcompany.eastsub.plugWiki.core

import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64

/**
 * Web の編集画面で画像を貼ってよい人（ゲームにログインできる人だけ）。
 *
 * 1. ゲーム内で `/plugwiki image` を実行すると、[issue] がトークンを作り、チャットに `<公開URL>/token/<トークン>` のリンクを出す
 * 2. リンクを開くと [redeem] がトークンを使い切り、そのブラウザーに許可（クッキー）を渡す
 * 3. 許可があるあいだ、編集画面に画像を貼れる（貼った画像は、そのプレイヤーの名前で一時置き場に入る）
 *
 * トークンは推測できない長さで、1 回だけ・[tokenTtl] で切れる。メモリにだけ置く（再起動すると消える）。
 */
class ImageAccess(
    private val tokenTtl: Duration = Duration.ofMinutes(10),
    val sessionTtl: Duration = Duration.ofHours(3),
    /** 1 人が 1 時間に貼れる枚数（極端な貼りすぎだけ止める） */
    private val maxPastesPerHour: Int = 60,
) {
    data class Session(val player: String, val expiresAt: Instant)

    private val random = SecureRandom()
    private val tokens = HashMap<String, Pair<String, Instant>>()
    private val sessions = HashMap<String, Session>()
    private val pastes = HashMap<String, ArrayDeque<Instant>>()

    @Synchronized
    fun issue(player: String, now: Instant = Instant.now()): String {
        expire(now)
        // 同じ人が何度も実行したら、前のリンクは使えなくする
        tokens.values.removeIf { it.first == player }
        check(tokens.size < 1000) { "リンクを作りすぎです。しばらくしてからもう一度試してください" }
        return newId().also { tokens[it] = player to now.plus(tokenTtl) }
    }

    /** トークンを使い切り、許可の id を返す（無効・期限切れなら null） */
    @Synchronized
    fun redeem(token: String, now: Instant = Instant.now()): Pair<String, Session>? {
        expire(now)
        val (player, _) = tokens.remove(token) ?: return null
        val s = Session(player, now.plus(sessionTtl))
        return newId().also { sessions[it] = s } to s
    }

    @Synchronized
    fun session(id: String?, now: Instant = Instant.now()): Session? {
        if (id.isNullOrEmpty()) return null
        expire(now)
        return sessions[id]
    }

    @Synchronized
    fun revoke(id: String?) {
        if (id != null) sessions.remove(id)
    }

    /** 貼ってよいか数える。多すぎれば IllegalArgumentException（利用者向けのメッセージ） */
    @Synchronized
    fun countPaste(player: String, now: Instant = Instant.now()) {
        val q = pastes.getOrPut(player) { ArrayDeque() }
        while (q.isNotEmpty() && q.first() <= now.minus(Duration.ofHours(1))) q.removeFirst()
        require(q.size < maxPastesPerHour) { "画像を貼りすぎです（1 時間に $maxPastesPerHour 枚まで）。しばらくしてからもう一度試してください" }
        q.addLast(now)
    }

    val tokenMinutes: Long get() = tokenTtl.toMinutes()
    val sessionHours: Long get() = sessionTtl.toHours()

    private fun expire(now: Instant) {
        tokens.values.removeIf { it.second <= now }
        sessions.values.removeIf { it.expiresAt <= now }
    }

    private fun newId(): String {
        val b = ByteArray(32)
        random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    companion object {
        const val COOKIE = "plugwiki_image"
        const val TOKEN_PREFIX = "/token/"
    }
}
