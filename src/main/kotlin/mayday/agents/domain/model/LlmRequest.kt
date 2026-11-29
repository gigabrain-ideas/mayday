package mayday.agents.domain.model

data class LlmRequest(
    val system: String,
    val messages: List<LlmMessage>,
    val tools: List<ToolSpec>,
    val maxTokens: Long = 16000,
)
