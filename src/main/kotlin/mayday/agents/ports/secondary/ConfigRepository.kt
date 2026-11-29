package mayday.agents.ports.secondary

import mayday.agents.domain.model.LlmConfig

interface ConfigRepository {
    suspend fun llm(): LlmConfig?
    suspend fun saveLlm(config: LlmConfig)
}
