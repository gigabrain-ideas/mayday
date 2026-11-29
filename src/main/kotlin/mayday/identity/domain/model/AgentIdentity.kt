package mayday.identity.domain.model

/** Agent identity as seen by the identity context; the agents context provides it. */
data class AgentIdentity(val id: String, val name: String, val role: OrgRole, val enabled: Boolean)

/** The unfinished run that a delegation token belongs to. */
data class DelegatedRun(val runId: String, val agent: AgentIdentity, val userId: String)
