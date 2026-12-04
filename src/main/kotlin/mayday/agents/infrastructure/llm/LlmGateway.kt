package mayday.agents.infrastructure.llm

import mayday.agents.domain.model.BudgetDepletedError
import mayday.agents.domain.model.CredentialMode
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmResponse
import mayday.agents.domain.primary.LlmConnection
import mayday.agents.domain.secondary.LlmProvider
import mayday.shared.domain.model.Unavailable
import mayday.shared.domain.secondary.SpanKind
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.infrastructure.credentials.CredentialProviderFactory
import mayday.shared.infrastructure.credentials.GatewayAuth
import mayday.shared.infrastructure.credentials.GatewayIdentity
import org.springframework.stereotype.Service

/** The [LlmProvider] of the built-in agent: one chat call through the AI gateway, in a `chat` span. */
@Service
class LlmGateway(
    private val connection: LlmConnection,
    private val credentials: CredentialProviderFactory,
    private val clients: LlmClientFactory,
    private val telemetry: Telemetry,
) : LlmProvider,
    GatewayIdentity {
    override suspend fun unavailable(): String? = connection.unavailable()

    override suspend fun gatewayAuth(): GatewayAuth {
        val e = connection.effective()
        val provider = if (e.config.credential == CredentialMode.NONE) null else credentials.create(e.spec)
        return GatewayAuth(e.config.effectiveAuthStyle, provider, e.config.headers)
    }

    /** HTTP 429 starts the budget pause, and the domain receives [BudgetDepletedError]. */
    override suspend fun complete(request: LlmRequest): LlmResponse {
        connection.unavailable()?.let { throw Unavailable(it) }
        val c = connection.effective().config
        val client = clients.create(c, gatewayAuth())
        return telemetry.span(
            if (c.model.isBlank()) "chat" else "chat ${c.model}",
            mapOf(
                "gen_ai.operation.name" to "chat",
                "gen_ai.provider.name" to c.provider,
                "gen_ai.request.model" to c.model,
                "mayday.agent.tools" to request.tools.size,
            ),
            SpanKind.CLIENT,
        ) { span ->
            val done =
                try {
                    client.complete(request)
                } catch (e: BudgetExhausted) {
                    val paused = connection.pause(e.retryAfter, e.message ?: "HTTP 429")
                    throw BudgetDepletedError(paused.until, paused.reason)
                }
            span.set("gen_ai.response.model", done.model.ifEmpty { null })
            span.set(
                "gen_ai.response.finish_reasons",
                listOf(
                    done.response.stopReason.name
                        .lowercase(),
                ),
            )
            span.set("gen_ai.usage.input_tokens", done.usage.inputTokens)
            span.set("gen_ai.usage.output_tokens", done.usage.outputTokens)
            if (telemetry.captureContent) {
                done.response.message.blocks.filterIsInstance<LlmBlock.Text>().forEach {
                    span.event(
                        "gen_ai.choice",
                        mapOf("text" to it.text.take(8000)),
                    )
                }
            }
            done.response
        }
    }
}
