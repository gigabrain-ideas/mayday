package mayday.agents.domain.model

import kotlinx.serialization.Serializable
import mayday.identity.domain.model.IssuedToken

@Serializable
data class AgentCredentials(val agent: AgentConfig, val token: IssuedToken? = null, val signingSecret: String? = null)
