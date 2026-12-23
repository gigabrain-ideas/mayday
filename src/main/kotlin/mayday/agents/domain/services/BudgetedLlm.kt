package mayday.agents.domain.services

import mayday.agents.domain.model.BudgetDepletedError
import mayday.agents.domain.model.BudgetExhausted
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmResponse
import mayday.agents.domain.primary.LlmConnection
import mayday.agents.domain.secondary.LlmProvider
import mayday.shared.domain.model.Unavailable
import org.springframework.stereotype.Component

/** The LLM of the built-in agent. No call goes out while the provider is not ready or its budget pause runs. */
@Component
class BudgetedLlm(
    private val provider: LlmProvider,
    private val connection: LlmConnection,
    private val pause: BudgetPause,
) {
    /** Null when the provider takes calls now, otherwise the reason. */
    suspend fun unavailable(): String? {
        if (!connection.effective().ready) return "The LLM provider is disabled or has no credential."
        return pause.current(BudgetPause.LLM)?.let { "The AI gateway budget of the agent is used up. Try again after ${it.until}." }
    }

    /** A refusal for budget starts the pause and throws [BudgetDepletedError]. */
    suspend fun complete(request: LlmRequest): LlmResponse {
        unavailable()?.let { throw Unavailable(it) }
        return try {
            provider.complete(request)
        } catch (e: BudgetExhausted) {
            val paused = pause.start(BudgetPause.LLM, e.retryAfter, e.message.orEmpty())
            throw BudgetDepletedError(paused.until, paused.reason)
        }
    }
}
