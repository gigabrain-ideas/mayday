package mayday.agents.domain.model

/** A new agent, or new credentials, with the webhook signing secret. The secret is in this answer only. */
data class AgentCredentials(
    val agent: Agent,
    val signingSecret: String? = null,
)
