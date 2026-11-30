package mayday.connections.ports.secondary

import mayday.connections.domain.model.LlmConfig

interface LlmConfigRepository {
    suspend fun llm(): LlmConfig?
    suspend fun saveLlm(config: LlmConfig)
}
