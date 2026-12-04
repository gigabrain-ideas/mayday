package mayday.organization.domain.model

/** Agent identity as seen by the organization context; the agents context provides it. [teams] are the teams that the agent is a member of. */
data class AgentIdentity(
    val id: String,
    val name: String,
    val role: OrgRole,
    val enabled: Boolean,
    val teams: Map<String, TeamRole> = emptyMap(),
)

/** The unfinished run that a delegation token belongs to. */
data class DelegatedRun(
    val runId: String,
    val agent: AgentIdentity,
    val userId: String,
)
