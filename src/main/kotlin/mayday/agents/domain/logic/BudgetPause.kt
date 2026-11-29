package mayday.agents.domain.logic

import mayday.agents.domain.model.BudgetExhausted
import mayday.agents.domain.model.LlmPause
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference

private val DEFAULT_PAUSE: Duration = Duration.ofMinutes(15)

/** After HTTP 429 the built-in agent makes no LLM call until the pause ends or an admin changes the LLM settings. */
@Component
class BudgetPause(private val clock: Clock) {
    private val pause = AtomicReference<LlmPause?>()

    fun current(): LlmPause? = pause.get()?.takeIf { it.until.isAfter(clock.instant()) }

    fun start(e: BudgetExhausted): LlmPause {
        val wait = (e.retryAfter ?: DEFAULT_PAUSE).coerceIn(Duration.ofSeconds(1), Duration.ofHours(24))
        return LlmPause(clock.instant().plus(wait), e.message ?: "HTTP 429").also(pause::set)
    }

    fun end() = pause.set(null)
}
