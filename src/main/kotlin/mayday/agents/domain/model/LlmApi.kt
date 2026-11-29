package mayday.agents.domain.model

import kotlinx.serialization.Serializable

/** Where the agent's API protocol comes from. */
@Serializable
enum class LlmApi(val id: String) {
    ANTHROPIC("anthropic"), OPENAI("openai");

    companion object {
        fun of(id: String): LlmApi = entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
            ?: throw mayday.shared.domain.model.Invalid("Provider must be anthropic or openai")
    }
}
