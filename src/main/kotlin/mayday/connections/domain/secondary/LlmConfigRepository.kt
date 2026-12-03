package mayday.connections.domain.secondary

import mayday.connections.domain.model.LlmConfig

interface LlmConfigRepository {
    suspend fun llm(): LlmConfig?
    suspend fun saveLlm(config: LlmConfig)
}
