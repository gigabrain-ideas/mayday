package mayday.agents.domain.services

import mayday.shared.domain.secondary.inmemory.TestClock
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BudgetPauseTest {
    private val clock = TestClock()
    private val pause = BudgetPause(clock)

    @Test
    fun `an administrator pauses agents for at least 1 second and at most 24 hours`() {
        assertEquals(clock.instant().plus(Duration.ofHours(24)), pause.start(Duration.ofDays(3), "429").until)
        assertEquals(clock.instant().plusSeconds(1), pause.start(Duration.ZERO, "429").until)
        assertEquals(clock.instant().plus(Duration.ofMinutes(15)), pause.start(null, "429").until)
    }

    @Test
    fun `agents start again when the pause ends or an administrator ends it`() {
        pause.start(Duration.ofMinutes(5), "429")
        clock.advance(Duration.ofMinutes(5))
        assertNull(pause.current())
        pause.start(Duration.ofMinutes(5), "429")
        pause.end()
        assertNull(pause.current())
    }
}
