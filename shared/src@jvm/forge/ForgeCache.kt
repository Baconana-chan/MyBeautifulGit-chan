package org.baconana.mybeautifulgit_chan.forge

/** Cache identity includes the account, so two accounts never share metadata. */
data class ForgeCacheKey(
    val connectionId: String,
    val method: String,
    val url: String,
)

data class ForgeCacheHit<T>(
    val value: T,
    val fetchedAtEpochMillis: Long,
    val stale: Boolean,
)

/**
 * Small in-memory TTL cache with an optional stale window.
 *
 * Fresh entries avoid repeated API calls; stale entries are returned only when
 * the caller explicitly asks for them after a network or server failure. The
 * cache is per process and never persisted: provider metadata is not a secret,
 * but a disk copy would outlive sign-out and account removal.
 */
class ForgeCache<K, V>(
    private val ttlMs: Long,
    private val maxEntries: Int = 128,
    private val staleTtlMs: Long = DEFAULT_STALE_TTL_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Entry<V>(val value: V, val fetchedAtEpochMillis: Long)

    private val entries = object : LinkedHashMap<K, Entry<V>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Entry<V>>): Boolean =
            size > maxEntries.coerceAtLeast(1)
    }

    @Synchronized
    fun get(key: K, allowStale: Boolean = false): ForgeCacheHit<V>? {
        val entry = entries[key] ?: return null
        val age = (now() - entry.fetchedAtEpochMillis).coerceAtLeast(0)
        val stale = ttlMs <= 0 || age >= ttlMs
        if (stale && !allowStale) return null
        if (stale && age > staleTtlMs.coerceAtLeast(0)) {
            entries.remove(key)
            return null
        }
        return ForgeCacheHit(
            value = entry.value,
            fetchedAtEpochMillis = entry.fetchedAtEpochMillis,
            stale = stale,
        )
    }

    @Synchronized
    fun put(key: K, value: V): ForgeCacheHit<V> {
        val fetchedAt = now()
        entries[key] = Entry(value, fetchedAt)
        return ForgeCacheHit(value, fetchedAt, stale = false)
    }

    @Synchronized
    fun invalidate(key: K) {
        entries.remove(key)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    companion object {
        const val DEFAULT_STALE_TTL_MS: Long = 24 * 60 * 60 * 1_000L
    }
}
