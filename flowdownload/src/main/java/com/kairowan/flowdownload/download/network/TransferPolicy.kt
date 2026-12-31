package com.kairowan.flowdownload.download.network

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

internal fun retryAfter(value: String?, now: Long): Long? {
    val text = value?.trim() ?: return null
    val seconds = text.toLongOrNull()
    if (seconds != null) {
        if (seconds < 0) return null
        return now + seconds.coerceAtMost((Long.MAX_VALUE - now) / 1000) * 1000
    }
    return runCatching {
        ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull()?.coerceAtLeast(now)
}

internal class SpeedWindow(startMs: Long, initial: Long) {
    private val samples = ArrayDeque<Pair<Long, Long>>().apply { add(startMs to initial) }

    fun speed(now: Long, bytes: Long): Long? {
        while (samples.size > 1 && samples[1].first <= now - 3000) samples.removeFirst()
        val (start, baseline) = samples.first()
        if (now - samples.last().first >= 100) samples.add(now to bytes)
        if (now <= start) return null
        return ((bytes - baseline) * 1000.0 / (now - start)).toLong()
    }
}

internal class RateLimit(private val bytesPerSecond: Long) {
    private val start = System.nanoTime()

    suspend fun throttle(bytes: Long) {
        if (bytesPerSecond <= 0) return
        val remaining = (bytes * 1000.0 / bytesPerSecond).toLong() - (System.nanoTime() - start) / 1_000_000
        if (remaining > 0) delay(remaining)
    }
}
