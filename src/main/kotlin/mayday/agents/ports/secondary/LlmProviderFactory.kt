package mayday.agents.ports.secondary

import mayday.agents.domain.model.GatewayAuth
import mayday.agents.domain.model.LlmConfig

fun interface LlmProviderFactory {
    fun create(config: LlmConfig, auth: GatewayAuth): LlmProvider
}
