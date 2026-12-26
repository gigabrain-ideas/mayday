package mayday.organization.domain.secondary

import mayday.organization.domain.model.AgentIdentity
import mayday.organization.domain.model.DelegatedRun
import mayday.organization.domain.model.TeamRole
import java.util.UUID

/** The agents context implements it: agents sign in, act for runs and are team members. */
interface AgentIdentityLookup {
    suspend fun find(agentId: UUID): AgentIdentity?

    /** The agent whose identity provider client is [clientId]. */
    suspend fun byClientId(clientId: String): AgentIdentity?

    /** The unfinished run of a delegation. A delegation token works only while its run is not finished. */
    suspend fun delegatedRun(delegationId: String): DelegatedRun?

    /** False when the run is finished or does not exist. */
    suspend fun runActive(runId: UUID): Boolean

    /** The agents that are members of the team. */
    suspend fun byTeam(teamId: UUID): List<AgentIdentity>

    /** Sets the role of the agent in the team. [role] null removes the agent from the team. */
    suspend fun setTeam(
        agentId: UUID,
        teamId: UUID,
        role: TeamRole?,
    ): AgentIdentity
}
