package mayday.agents.domain.model

import mayday.organization.domain.model.AgentIdentity
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.TeamRole
import java.time.Instant
import java.util.UUID

data class Agent(
    val id: UUID,
    val name: String,
    val description: String = "",
    val kind: AgentKind,
    val delivery: Delivery = Delivery.PUSH,
    val endpointUrl: String? = null,
    val secretSealed: String = "",
    val actions: Set<AgentAction>,
    val triggers: List<AgentTrigger> = emptyList(),
    val role: OrgRole = OrgRole.VIEWER,
    val enabled: Boolean = true,
    val instructions: String = "",
    /** The identity provider client of an external agent: its service account acts as the agent. */
    val clientId: String? = null,
    /** The teams that the agent is a member of, with its role in each. */
    val teams: Map<UUID, TeamRole> = emptyMap(),
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    /** What the organization context knows about the agent. */
    fun identity() = AgentIdentity(id, name, role, enabled, teams)
}

/** A fixed uuid for the built-in agent. */
val INTERNAL_AGENT_ID: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001")
