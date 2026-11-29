package mayday.agents.ports.secondary

import mayday.agents.domain.model.BudgetExhausted
import mayday.agents.domain.model.GatewayAuth
import mayday.agents.domain.model.GatewayError
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmResponse

/**
 * Provider contract: send [GatewayAuth.headers] on every call; on HTTP 401 call [GatewayAuth.invalidate] and retry once;
 * on HTTP 429 throw [BudgetExhausted] and never retry; other failures throw [GatewayError].
 */
interface LlmProvider {
    suspend fun complete(request: LlmRequest): LlmResponse
}
