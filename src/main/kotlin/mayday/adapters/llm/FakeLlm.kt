package mayday.adapters.llm

import kotlinx.coroutines.delay
import mayday.agents.BudgetExhausted
import mayday.agents.GatewayAuth
import mayday.agents.LlmBlock
import mayday.agents.LlmConfig
import mayday.agents.LlmMessage
import mayday.agents.LlmProvider
import mayday.agents.LlmProviderFactory
import mayday.agents.LlmRequest
import mayday.agents.LlmResponse
import mayday.agents.LlmRole
import mayday.agents.LlmUsage
import mayday.agents.StopReason
import java.time.Duration

/**
 * LLM provider for local runs and tests. It makes no network call and needs no credential of a real provider.
 * [Mode.REPLY] answers [reply] to every call (after [latency]); [Mode.BUDGET_EXHAUSTED] refuses every call as a gateway
 * that answers HTTP 429 does. Tests change [mode] while the application runs.
 */
class FakeLlm(
    @Volatile var mode: Mode = Mode.REPLY,
    val reply: String = DEFAULT_REPLY,
    val latency: Duration = Duration.ZERO,
    val retryAfter: Duration? = null,
) : LlmProviderFactory, LlmProvider {
    enum class Mode { REPLY, BUDGET_EXHAUSTED }

    override fun create(config: LlmConfig, auth: GatewayAuth): LlmProvider = this

    override suspend fun complete(request: LlmRequest): LlmResponse {
        if (!latency.isZero) delay(latency.toMillis())
        if (mode == Mode.BUDGET_EXHAUSTED) throw BudgetExhausted(retryAfter, "Simulated by MAYDAY_LLM_FAKE.")
        return LlmResponse(
            LlmMessage(LlmRole.ASSISTANT, listOf(LlmBlock.Text(reply))),
            StopReason.END,
            LlmUsage(inputTokens = request.messages.size.toLong(), outputTokens = reply.length.toLong() / 4 + 1),
            MODEL,
        )
    }

    companion object {
        const val MODEL = "fake"
        const val DEFAULT_REPLY = "Fake LLM reply. Mayday runs with MAYDAY_LLM_FAKE: no real model read this incident."

        /** "reply" or "budget-exhausted" (any case, '-' or '_'); empty gives null. */
        fun mode(value: String): Mode? = value.trim().ifEmpty { null }?.let { v ->
            Mode.entries.firstOrNull { it.name.equals(v.replace('-', '_'), ignoreCase = true) }
                ?: throw IllegalArgumentException("MAYDAY_LLM_FAKE must be one of reply, budget-exhausted")
        }
    }
}
