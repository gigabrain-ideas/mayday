package mayday.infrastructure.llm

import java.time.Instant

/** The built-in agent makes no LLM call before [until]. */
data class LlmPause(val until: Instant, val reason: String)
