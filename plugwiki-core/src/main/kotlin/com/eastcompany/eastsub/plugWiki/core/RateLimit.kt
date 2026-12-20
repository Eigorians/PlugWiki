package com.eastcompany.eastsub.plugWiki.core

import java.util.concurrent.ConcurrentHashMap

/**
 * IP ごとの回数制限（トークンバケット）。1 分間に [perMinute] 回まで。
 * 使わずにいた分はたまり、一度に [perMinute] 回まで続けて使える。0 以下なら制限しない。
 */
internal class RateLimiter(private val perMinute: Int, private val nanoTime: () -> Long = System::nanoTime) {
    private class Bucket(var tokens: Double, var last: Long)

    private val buckets = ConcurrentHashMap<String, Bucket>()

    /** 1 回使えるなら true。使えないなら false（その回は数えない） */
    fun tryAcquire(key: String): Boolean {
        if (perMinute <= 0) return true
        val now = nanoTime()
        if (buckets.size > MAX_KEYS) cleanup(now)
        val b = buckets.computeIfAbsent(key) { Bucket(perMinute.toDouble(), now) }
        synchronized(b) {
            val refill = (now - b.last) / 60_000_000_000.0 * perMinute
            b.tokens = minOf(perMinute.toDouble(), b.tokens + refill)
            b.last = now
            if (b.tokens < 1.0) return false
            b.tokens -= 1.0
            return true
        }
    }

    /** 1 分以上使われていない IP は、満タンに戻っているので忘れる */
    private fun cleanup(now: Long) {
        buckets.entries.removeIf { now - it.value.last > 60_000_000_000L }
    }

    private companion object {
        const val MAX_KEYS = 10_000
    }
}
