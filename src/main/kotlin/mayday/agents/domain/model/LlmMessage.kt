package mayday.agents.domain.model

import kotlinx.serialization.json.JsonObject

sealed interface LlmBlock {
    data class Text(
        val text: String,
    ) : LlmBlock

    data class ToolUse(
        val id: String,
        val name: String,
        val input: JsonObject,
    ) : LlmBlock

    data class ToolResult(
        val toolUseId: String,
        val content: String,
        val isError: Boolean,
    ) : LlmBlock
}

enum class LlmRole { USER, ASSISTANT }

/** [raw] lets a provider round-trip its native message (for example thinking blocks) without loss. */
data class LlmMessage(
    val role: LlmRole,
    val blocks: List<LlmBlock>,
    val raw: Any? = null,
)
