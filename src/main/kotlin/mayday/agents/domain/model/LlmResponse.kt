package mayday.agents.domain.model

enum class StopReason { END, TOOL_USE, MAX_TOKENS, REFUSAL, OTHER }

data class LlmUsage(val inputTokens: Long = 0, val outputTokens: Long = 0)

/** [model] is the model that answered, when the provider reports it. */
data class LlmResponse(val message: LlmMessage, val stopReason: StopReason, val usage: LlmUsage = LlmUsage(), val model: String = "")
