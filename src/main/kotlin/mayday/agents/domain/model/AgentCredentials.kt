package mayday.agents.domain.model

import mayday.identity.domain.model.IssuedToken

data class AgentCredentials(val agent: AgentConfig, val token: IssuedToken? = null, val signingSecret: String? = null)
