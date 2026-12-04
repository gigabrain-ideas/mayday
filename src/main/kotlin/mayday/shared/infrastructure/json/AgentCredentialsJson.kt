package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.AgentCredentials

@Serializable
data class AgentCredentialsJson(
    val agent: AgentConfigJson,
    val signingSecret: String? = null,
)

fun AgentCredentials.toJson() = AgentCredentialsJson(agent = agent.toJson(), signingSecret = signingSecret)
