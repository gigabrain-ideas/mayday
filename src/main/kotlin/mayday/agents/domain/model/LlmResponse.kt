package mayday.agents.domain.model

enum class StopReason { END, TOOL_USE, MAX_TOKENS, REFUSAL, OTHER }

data class LlmResponse(
    val message: LlmMessage,
    val stopReason: StopReason,
)
