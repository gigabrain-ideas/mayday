package mayday.shared.domain.logic

import kotlinx.coroutines.CompletableDeferred
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The first page of the lists that every open tab shows (alerts, incidents) and their counts. After one event, thousands of tabs
 * reload the same list: one load serves all of them, and callers that arrive while it runs wait for it (single flight).
 * [invalidate] marks every entry stale. During a storm events arrive faster than a load takes, so a load that started less than
 * [coalesce] ago still serves new callers: at most one load per key in that time, and data at most that old. [ttl] bounds an entry
 * whose event was lost. Read access is the same for every reader, so the key has nothing from the caller. Bounded to [maxKeys].
 */
class ListCache<K : Any, V>(
    private val clock: Clock,
    private val ttl: Duration = Duration.ofSeconds(30),
    private val coalesce: Duration = Duration.ofMillis(500),
    private val maxKeys: Int = 1_000,
) {
    private class Entry<V>(val value: V, val at: Instant, val generation: Long)
    private class Load<V>(val result: CompletableDeferred<V>, val startedAt: Instant, val generation: Long)
    private val entries = ConcurrentHashMap<K, Entry<V>>()
    private val loading = ConcurrentHashMap<K, Load<V>>()
    private val generation = AtomicLong()

    suspend fun get(key: K, load: suspend () -> V): V {
        val now = clock.instant()
        val g = generation.get()
        entries[key]?.takeIf { it.generation == g && it.at.plus(ttl).isAfter(now) }?.let { return it.value }
        while (true) {
            val running = loading[key]
            if (running != null && (running.generation == g || running.startedAt.plus(coalesce).isAfter(now))) return running.result.await()
            val mine = Load(CompletableDeferred<V>(), now, g)
            val won = if (running == null) loading.putIfAbsent(key, mine) == null else loading.replace(key, running, mine)
            if (!won) continue
            try {
                val v = load()
                if (generation.get() == g) {
                    if (entries.size >= maxKeys) entries.clear()
                    entries[key] = Entry(v, now, g)
                }
                mine.result.complete(v)
                return v
            } catch (e: Throwable) {
                mine.result.completeExceptionally(e)
                throw e
            } finally {
                loading.remove(key, mine)
            }
        }
    }

    /** Marks every entry stale: the next caller loads again, or joins a load that started less than [coalesce] ago. */
    fun invalidate() {
        generation.incrementAndGet()
    }
}
