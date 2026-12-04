package mayday.agents.domain.model

import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.TeamRole
import java.time.Instant

data class Agent(
    val id: String,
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
    val teams: Map<String, TeamRole> = emptyMap(),
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** A fixed uuid in the 32 hex form of all ids. */
const val INTERNAL_AGENT_ID = "00000000000000000000000000000001"
