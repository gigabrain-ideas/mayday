package mayday.infrastructure.llm

import mayday.infrastructure.llm.LlmInput
import mayday.infrastructure.llm.LlmView
import mayday.identity.domain.model.Principal

/** The LLM provider of the built-in agent. Environment settings override the stored settings and lock them. */
interface LlmSettings {
    suspend fun llm(by: Principal): LlmView

    /** A change ends a budget pause. */
    suspend fun updateLlm(by: Principal, input: LlmInput): LlmView
}
