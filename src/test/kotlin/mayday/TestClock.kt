package mayday

import java.time.Instant

/** A clock that tests move by hand. */
class TestClock(@Volatile var at: Instant = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)) : java.time.Clock() {
    override fun instant(): Instant = at
    override fun getZone(): java.time.ZoneId = java.time.ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId): java.time.Clock = this
    fun advance(d: java.time.Duration) { at = at.plus(d) }
}
