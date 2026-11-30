package mayday.infrastructure.llm

import mayday.infrastructure.llm.LlmConfig

interface LlmConfigRepository {
    suspend fun llm(): LlmConfig?
    suspend fun saveLlm(config: LlmConfig)
}
