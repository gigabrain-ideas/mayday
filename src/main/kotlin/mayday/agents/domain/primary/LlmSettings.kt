package mayday.agents.domain.primary

import mayday.agents.domain.model.LlmInput
import mayday.agents.domain.model.LlmView
import mayday.organization.domain.model.Principal

/** The LLM provider of the built-in agent. Environment settings override the stored settings and lock them. */
interface LlmSettings {
    suspend fun llm(): LlmView

    /** A change ends a budget pause. */
    suspend fun updateLlm(input: LlmInput): LlmView
}
