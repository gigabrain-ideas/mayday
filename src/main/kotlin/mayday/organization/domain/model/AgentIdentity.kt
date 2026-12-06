package mayday.organization.domain.model

import java.util.UUID

/** Agent identity as seen by the organization context; the agents context provides it. [teams] are the teams that the agent is a member of. */
data class AgentIdentity(
    val id: UUID,
    val name: String,
    val role: OrgRole,
    val enabled: Boolean,
    val teams: Map<UUID, TeamRole> = emptyMap(),
)

/** The unfinished run that a delegation token belongs to. */
data class DelegatedRun(
    val runId: UUID,
    val agent: AgentIdentity,
    val userId: UUID,
)
