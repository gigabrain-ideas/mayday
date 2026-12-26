package mayday.agents.infrastructure.llm

import mayday.agents.domain.model.BudgetExhausted
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmResponse
import mayday.shared.infrastructure.credentials.GatewayAuth

data class LlmUsage(
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
)

/** The answer of the provider with the data for telemetry: [model] is the model that answered, when the provider reports it. */
data class LlmCompletion(
    val response: LlmResponse,
    val usage: LlmUsage = LlmUsage(),
    val model: String = "",
) {
    val message get() = response.message
    val stopReason get() = response.stopReason
}

/**
 * One API protocol of a provider. Contract: send [GatewayAuth.headers] on every call; on HTTP 401 call [GatewayAuth.invalidate]
 * and retry once; on HTTP 429 throw [BudgetExhausted] and never retry; other failures throw [mayday.shared.infrastructure.credentials.GatewayError].
 */
fun interface LlmClient {
    suspend fun complete(request: LlmRequest): LlmCompletion
}

fun interface LlmClientFactory {
    fun create(
        config: LlmConfig,
        auth: GatewayAuth,
    ): LlmClient
}
