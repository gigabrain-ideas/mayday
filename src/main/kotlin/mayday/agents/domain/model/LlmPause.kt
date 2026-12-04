package mayday.agents.domain.model

import java.time.Instant

/** The built-in agent makes no LLM call before [until]. */
data class LlmPause(
    val until: Instant,
    val reason: String,
)
