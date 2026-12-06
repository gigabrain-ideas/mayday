package mayday.shared.domain.secondary.inmemory

import mayday.Resettable
import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Primary
import java.time.Instant

/** A clock that tests move by hand. */
@TestComponent
@Primary
class TestClock(
    @Volatile var at: Instant = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS),
) : java.time.Clock(),
    Resettable {
    override fun instant(): Instant = at

    override fun getZone(): java.time.ZoneId = java.time.ZoneOffset.UTC

    override fun withZone(zone: java.time.ZoneId): java.time.Clock = this

    override fun reset() {
        at = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
    }

    fun advance(d: java.time.Duration) {
        at = at.plus(d)
    }
}
