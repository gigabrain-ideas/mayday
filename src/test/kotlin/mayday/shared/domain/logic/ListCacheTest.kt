package mayday.shared.domain.logic

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import mayday.TestClock
import mayday.suspendTest

/** One load serves every tab that reloads the same list; a change during a load is never served from that load. */
class ListCacheTest {
    @Test
    fun `concurrent callers share one load`() = suspendTest {
        val cache = mayday.shared.domain.logic.ListCache<String, Int>(java.time.Clock.systemUTC())
        val loads = java.util.concurrent.atomic.AtomicInteger()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val callers = List(100) { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { cache.get("k") { loads.incrementAndGet(); gate.await(); 42 } } }
        kotlinx.coroutines.delay(100)
        gate.complete(Unit)
        assertEquals(List(100) { 42 }, callers.map { it.await() })
        assertEquals(1, loads.get())
    }

    @Test
    fun `an invalidation during a load is not served from that load`() = suspendTest {
        val cache = mayday.shared.domain.logic.ListCache<String, Int>(java.time.Clock.systemUTC(), coalesce = java.time.Duration.ZERO)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val old = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { cache.get("k") { gate.await(); 1 } }
        kotlinx.coroutines.delay(50)
        cache.invalidate()
        assertEquals(2, cache.get("k") { 2 }, "a caller after the change starts a new load")
        gate.complete(Unit)
        assertEquals(1, old.await())
        assertEquals(2, cache.get("k") { 3 }, "the old load did not overwrite the new value")
    }

    @Test
    fun `during a storm of changes a key loads at most once in the coalesce time`() = suspendTest {
        val clock = TestClock()
        val cache = mayday.shared.domain.logic.ListCache<String, Int>(clock)
        val loads = java.util.concurrent.atomic.AtomicInteger()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val first = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { cache.get("k") { loads.incrementAndGet(); gate.await(); 1 } }
        kotlinx.coroutines.delay(50)
        repeat(20) { cache.invalidate() }
        val joined = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { cache.get("k") { loads.incrementAndGet(); 2 } }
        kotlinx.coroutines.delay(50)
        gate.complete(Unit)
        assertEquals(1, first.await()); assertEquals(1, joined.await())
        assertEquals(1, loads.get(), "a caller within the coalesce time joins the running load")
        clock.at = clock.at.plusMillis(600)
        assertEquals(3, cache.get("k") { loads.incrementAndGet(); 3 }, "after the coalesce time a change is loaded")
    }

    @Test
    fun `an entry older than the time to live is loaded again`() = suspendTest {
        val clock = TestClock()
        val cache = mayday.shared.domain.logic.ListCache<String, Int>(clock)
        assertEquals(1, cache.get("k") { 1 })
        assertEquals(1, cache.get("k") { 2 })
        clock.at = clock.at.plusSeconds(31)
        assertEquals(3, cache.get("k") { 3 })
    }
}
