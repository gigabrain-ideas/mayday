package mayday.connections.domain.primary

import mayday.connections.domain.model.LlmInput
import mayday.connections.domain.model.LlmView
import mayday.organization.domain.model.Principal

/** The LLM provider of the built-in agent. Environment settings override the stored settings and lock them. */
interface LlmSettings {
    suspend fun llm(): LlmView

    /** A change ends a budget pause. */
    suspend fun updateLlm(input: LlmInput): LlmView
}
