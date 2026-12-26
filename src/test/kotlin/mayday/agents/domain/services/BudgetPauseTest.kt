package mayday.agents.domain.services

import mayday.agents.domain.services.BudgetPause.Companion.LLM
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
        assertEquals(clock.instant().plus(Duration.ofHours(24)), pause.start(LLM, Duration.ofDays(3), "429").until)
        assertEquals(clock.instant().plusSeconds(1), pause.start(LLM, Duration.ZERO, "429").until)
        assertEquals(clock.instant().plus(Duration.ofMinutes(15)), pause.start(LLM, null, "429").until)
    }

    @Test
    fun `agents start again when the pause ends or an administrator ends it`() {
        pause.start(LLM, Duration.ofMinutes(5), "429")
        clock.advance(Duration.ofMinutes(5))
        assertNull(pause.current(LLM))
        pause.start(LLM, Duration.ofMinutes(5), "429")
        pause.end(LLM)
        assertNull(pause.current(LLM))
    }

    @Test
    fun `a tools server is out of budget and the LLM and the other tools servers go on`() {
        val paused = pause.start("mcp:metrics", Duration.ofMinutes(5), "429")
        assertEquals(paused, pause.current("mcp:metrics"))
        assertNull(pause.current(LLM))
        assertNull(pause.current("mcp:logs"))
        pause.end(LLM)
        assertEquals(paused, pause.current("mcp:metrics"), "the end of another pause does not end this one")
    }
}
