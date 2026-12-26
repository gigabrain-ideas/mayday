package mayday.agents.domain.secondary

import mayday.agents.domain.model.BudgetExhausted
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmResponse

/**
 * The language model of the built-in agent. The adapter owns the protocol and the credentials.
 * [complete] throws [BudgetExhausted] when the provider refuses the call for budget, and never retries it.
 */
fun interface LlmProvider {
    suspend fun complete(request: LlmRequest): LlmResponse
}
