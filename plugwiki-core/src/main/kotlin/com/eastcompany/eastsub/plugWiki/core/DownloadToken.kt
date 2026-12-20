package com.eastcompany.eastsub.plugWiki.core

import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 配る zip の一時的な URL（`/dl/...?t=<期限>.<回数>.<印>.<プレイヤー>.<署名>`）。
 *
 * - プラグインがプレイヤーにパックを送るたびに作る。決めた回数と期限までしか落とせない
 * - API キーで署名するので、中継モードのサーバーも通信せずに作れ、メインの Wiki は確かめるだけでよい
 * - 署名には zip の名前（サーバー ID/プラグイン名/ファイル名.zip）も入るので、ほかの zip には使えない
 * - プレイヤーの UUID を入れると、落とされたときにプラグインへ知らせられる（DownloadEvent。書き換えれば署名が合わない）
 */
internal object DownloadToken {
    const val PARAM = "t"
    val DEFAULT_VALID: Duration = Duration.ofMinutes(30)
    const val DEFAULT_USES = 3
    val MAX_VALID: Duration = Duration.ofDays(1)
    const val MAX_USES = 100

    private val random = SecureRandom()

    fun create(apiKey: String, fullName: String, uses: Int, validFor: Duration, player: java.util.UUID? = null, now: Instant = Instant.now()): String {
        require(uses in 1..MAX_USES) { "回数は 1 から $MAX_USES までです: $uses" }
        require(!validFor.isNegative && !validFor.isZero && validFor <= MAX_VALID) { "期限は 1 秒から 1 日までです: $validFor" }
        val expires = now.plus(validFor).epochSecond
        val nonce = HexFormat.of().formatHex(ByteArray(8).also { random.nextBytes(it) })
        val who = player?.toString() ?: NO_PLAYER
        return "$expires.$uses.$nonce.$who.${sign(apiKey, fullName, expires, uses, nonce, who)}"
    }

    /** 確かめた結果。ok なら [nonce] と [uses] と [expires] で回数を数える */
    sealed interface Check {
        data class Ok(val nonce: String, val uses: Int, val expires: Long, val player: java.util.UUID? = null) : Check
        data class Bad(val reason: String) : Check
    }

    fun check(apiKey: String, fullName: String, token: String, now: Instant = Instant.now()): Check {
        val parts = token.split('.')
        if (parts.size != 5) return Check.Bad("URL が正しくありません")
        val expires = parts[0].toLongOrNull() ?: return Check.Bad("URL が正しくありません")
        val uses = parts[1].toIntOrNull()?.takeIf { it in 1..MAX_USES } ?: return Check.Bad("URL が正しくありません")
        val nonce = parts[2]
        val who = parts[3]
        if (!java.security.MessageDigest.isEqual(sign(apiKey, fullName, expires, uses, nonce, who).toByteArray(), parts[4].toByteArray())) {
            return Check.Bad("URL が正しくありません")
        }
        if (now.epochSecond > expires) return Check.Bad("この URL の期限が切れています")
        val player = if (who == NO_PLAYER) null else runCatching { java.util.UUID.fromString(who) }.getOrNull() ?: return Check.Bad("URL が正しくありません")
        return Check.Ok(nonce, uses, expires, player)
    }

    private const val NO_PLAYER = "-"

    private fun sign(apiKey: String, fullName: String, expires: Long, uses: Int, nonce: String, player: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(("plugwiki-download:" + apiKey).toByteArray(), "HmacSHA256"))
        val sig = mac.doFinal("$fullName\n$expires\n$uses\n$nonce\n$player".toByteArray())
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sig.copyOf(18))
    }

    /** URL に付ける（?v= があれば &t=、無ければ ?t=） */
    fun append(url: String, token: String): String = url + (if ('?' in url) "&" else "?") + "$PARAM=$token"
}

/** 一時的な URL の使った回数（メインの Wiki のメモリだけに持つ。期限を過ぎたものは忘れる） */
internal class TokenUses {
    private class Use(val expires: Long) {
        var count = 0
    }

    private val uses = ConcurrentHashMap<String, Use>()

    /** 1 回使えるなら数えて true */
    fun tryUse(ok: DownloadToken.Check.Ok, now: Instant = Instant.now()): Boolean {
        if (uses.size > 50_000) uses.entries.removeIf { it.value.expires < now.epochSecond }
        val u = uses.computeIfAbsent(ok.nonce) { Use(ok.expires) }
        synchronized(u) {
            if (u.count >= ok.uses) return false
            u.count++
            return true
        }
    }
}
