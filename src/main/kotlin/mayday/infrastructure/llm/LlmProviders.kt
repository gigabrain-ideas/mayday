package mayday.infrastructure.llm

import mayday.agents.domain.model.GatewayAuth
import mayday.agents.domain.model.LlmApi
import mayday.agents.domain.model.LlmConfig
import mayday.agents.ports.secondary.LlmProvider
import mayday.agents.ports.secondary.LlmProviderFactory
import mayday.shared.ports.secondary.Telemetry

/** Selects the adapter for the configured API protocol. */
class LlmProviders(private val telemetry: Telemetry, private val retry: RetryPolicy = RetryPolicy.DEFAULT) : LlmProviderFactory {
    override fun create(config: LlmConfig, auth: GatewayAuth): LlmProvider = when (config.api) {
        LlmApi.ANTHROPIC -> AnthropicProvider(gatewayHttp, config, auth, telemetry, retry)
        LlmApi.OPENAI -> OpenAiProvider(gatewayHttp, config, auth, telemetry, retry)
    }
}
