package org.baconana.mybeautifulgit_chan.forge

import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRateLimit
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Parses GitHub/GitLab rate-limit headers, including HTTP-date `Retry-After`. */
object ForgeRateLimits {
    fun parse(headers: Map<String, List<String>>, nowEpochMillis: Long): ForgeRateLimit? {
        // GitHub sends X-RateLimit-*, GitLab sends RateLimit-* without the X.
        fun headerAny(vararg names: String): String? =
            names.firstNotNullOfOrNull { name -> header(headers, name) }

        val limit = headerAny("x-ratelimit-limit", "ratelimit-limit")
            ?.toIntOrNull()
            ?.coerceAtLeast(0)
        val remaining = headerAny("x-ratelimit-remaining", "ratelimit-remaining")
            ?.toIntOrNull()
            ?.coerceAtLeast(0)
        val reset = headerAny("x-ratelimit-reset", "ratelimit-reset")
            ?.toLongOrNull()
            ?.coerceAtLeast(0)
            ?.let { seconds -> seconds * 1_000 }
        val retryAt = header(headers, "retry-after")?.let { parseRetryAfter(it, nowEpochMillis) }
        if (limit == null && remaining == null && reset == null && retryAt == null) return null
        return ForgeRateLimit(
            limit = limit,
            remaining = remaining,
            resetAtEpochMillis = reset,
            retryAtEpochMillis = retryAt,
        )
    }

    private fun parseRetryAfter(value: String, nowEpochMillis: Long): Long? {
        val clean = value.trim()
        clean.toLongOrNull()?.let { seconds ->
            return nowEpochMillis + seconds.coerceAtLeast(0) * 1_000
        }
        return runCatching {
            ZonedDateTime.parse(clean, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant()
                .toEpochMilli()
        }.getOrNull()
    }

    private fun header(headers: Map<String, List<String>>, name: String): String? =
        headers.entries
            .firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value
            ?.firstOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
}

/**
 * In-memory limiter per connection. It never retries: it only prevents a request
 * that the provider has already said would fail, and keeps the reset time for UI.
 */
class ForgeRateLimiter(
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val states = mutableMapOf<String, ForgeRateLimit>()

    @Synchronized
    fun record(connectionId: String, rateLimit: ForgeRateLimit) {
        val previous = states[connectionId]
        states[connectionId] = ForgeRateLimit(
            limit = rateLimit.limit ?: previous?.limit,
            remaining = rateLimit.remaining ?: previous?.remaining,
            resetAtEpochMillis = rateLimit.resetAtEpochMillis ?: previous?.resetAtEpochMillis,
            retryAtEpochMillis = rateLimit.retryAtEpochMillis ?: previous?.retryAtEpochMillis,
        )
    }

    @Synchronized
    fun current(connectionId: String): ForgeRateLimit? = states[connectionId]

    /** Non-null when new requests should be refused until the returned reset. */
    @Synchronized
    fun blocked(connectionId: String): ForgeRateLimit? {
        val state = states[connectionId] ?: return null
        val until = state.blockedUntil(now()) ?: return null
        return state.copy(resetAtEpochMillis = until)
    }

    @Synchronized
    fun clear(connectionId: String) {
        states.remove(connectionId)
    }

    @Synchronized
    fun clearAll() {
        states.clear()
    }
}
