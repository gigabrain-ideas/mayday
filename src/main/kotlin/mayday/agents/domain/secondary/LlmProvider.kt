package mayday.agents.domain.secondary

import mayday.agents.domain.model.BudgetDepletedError
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmResponse

/**
 * The language model of the built-in agent. The adapter owns the provider, the model and the credentials.
 * [complete] throws [BudgetDepletedError] when the budget is depleted and never retries.
 */
interface LlmProvider {
    /** Null when the provider takes calls now, otherwise the reason. */
    suspend fun unavailable(): String?

    suspend fun complete(request: LlmRequest): LlmResponse
}
