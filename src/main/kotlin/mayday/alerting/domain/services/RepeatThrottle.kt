package mayday.alerting.domain.services

import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Lets one announcement per key through in each interval. Bounded: old keys are removed when the map grows. */
internal class RepeatThrottle(
    private val interval: Duration,
    private val maxKeys: Int = 50_000,
) {
    private val last = java.util.concurrent.ConcurrentHashMap<UUID, Instant>()

    fun due(
        key: UUID,
        now: Instant,
    ): Boolean {
        if (last.size > maxKeys) last.entries.removeIf { it.value.plus(interval).isBefore(now) }
        var due = false
        last.compute(key) { _, prev ->
            if (prev == null || !prev.plus(interval).isAfter(now)) {
                due = true
                now
            } else {
                prev
            }
        }
        return due
    }
}
