package mayday.agents.infrastructure.llm

import mayday.shared.infrastructure.credentials.GatewayAuth
import mayday.connections.domain.model.LlmApi
import mayday.connections.domain.model.LlmConfig

import mayday.agents.infrastructure.llm.LlmClientFactory
import mayday.shared.domain.secondary.Telemetry

/** Selects the adapter for the configured API protocol. */
class LlmProviders(private val telemetry: Telemetry, private val retry: RetryPolicy = RetryPolicy.DEFAULT) : LlmClientFactory {
    override fun create(config: LlmConfig, auth: GatewayAuth): LlmClient = when (config.api) {
        LlmApi.ANTHROPIC -> AnthropicProvider(gatewayHttp, config, auth, telemetry, retry)
        LlmApi.OPENAI -> OpenAiProvider(gatewayHttp, config, auth, telemetry, retry)
    }
}
