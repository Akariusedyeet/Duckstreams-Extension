package eu.kanade.tachiyomi.animeextension.all.duckstreams

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Small thread-safe, access-ordered TTL cache used for Stremio addon responses. Keeping it local
 * to the source (instead of relying only on OkHttp's HTTP cache) avoids re-parsing large catalog,
 * stream, and subtitle payloads that providers often serve with short or no cache headers.
 */
internal class TtlCache<K, V>(
    private val ttlMillis: Long,
    private val maxEntries: Int = 128,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Entry<V>(val value: V, val expiresAt: Long)

    private val entries = object : LinkedHashMap<K, Entry<V>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Entry<V>>?): Boolean = size > maxEntries
    }

    @Synchronized
    fun get(key: K): V? {
        val entry = entries[key] ?: return null
        if (entry.expiresAt <= clock()) {
            entries.remove(key)
            return null
        }
        return entry.value
    }

    @Synchronized
    fun put(key: K, value: V, ttlMillis: Long = this.ttlMillis) {
        entries[key] = Entry(value, clock() + ttlMillis)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }
}

/** Runs [block] over [items] with at most [limit] concurrent coroutines, preserving input order. */
internal suspend fun <T, R> List<T>.mapBounded(limit: Int, block: suspend (T) -> R): List<R> = coroutineScope {
    val semaphore = Semaphore(limit.coerceAtLeast(1))
    map { item ->
        async {
            semaphore.withPermit { block(item) }
        }
    }.awaitAll()
}
