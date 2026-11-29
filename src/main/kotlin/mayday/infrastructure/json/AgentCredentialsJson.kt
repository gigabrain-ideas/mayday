package mayday.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.AgentCredentials

@Serializable
data class AgentCredentialsJson(
    val agent: AgentConfigJson,
    val token: IssuedTokenJson? = null,
    val signingSecret: String? = null,
)

fun AgentCredentials.toJson() = AgentCredentialsJson(agent = agent.toJson(), token = token?.toJson(), signingSecret = signingSecret)
