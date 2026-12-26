package mayday.agents.domain.services

import mayday.agents.domain.model.Pause
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

private val DEFAULT_PAUSE: Duration = Duration.ofMinutes(15)

/**
 * After HTTP 429 nothing calls the resource (the LLM or one MCP server) until its pause ends.
 * A pause of one resource does not stop the others. An admin who changes the LLM settings ends the pause of the LLM.
 */
@Component
class BudgetPause(
    private val clock: Clock,
) {
    private val pauses = ConcurrentHashMap<String, Pause>()

    fun current(resource: String): Pause? = pauses[resource]?.takeIf { it.until.isAfter(clock.instant()) }

    /** [retryAfter] is the wait that the resource states: at least 1 second and at most 24 hours, or 15 minutes when it states none. */
    fun start(
        resource: String,
        retryAfter: Duration?,
        reason: String,
    ): Pause {
        val wait = (retryAfter ?: DEFAULT_PAUSE).coerceIn(Duration.ofSeconds(1), Duration.ofHours(24))
        return Pause(clock.instant().plus(wait), reason).also { pauses[resource] = it }
    }

    fun end(resource: String) {
        pauses.remove(resource)
    }

    companion object {
        const val LLM = "llm"
    }
}
