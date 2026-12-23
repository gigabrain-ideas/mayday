package mayday.agents.domain.model

import mayday.shared.domain.model.Invalid

/** Where the agent's API protocol comes from. */
enum class LlmApi(
    val id: String,
    val defaultAuthStyle: AuthStyle,
) {
    ANTHROPIC("anthropic", AuthStyle.API_KEY),
    OPENAI("openai", AuthStyle.BEARER),
    ;

    companion object {
        fun of(id: String): LlmApi =
            entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
                ?: throw Invalid("Provider must be anthropic or openai")
    }
}
