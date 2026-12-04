package mayday.agents.domain.secondary

import mayday.agents.domain.model.LlmConfig

interface LlmConfigRepository {
    suspend fun llm(): LlmConfig?

    suspend fun saveLlm(config: LlmConfig)
}
