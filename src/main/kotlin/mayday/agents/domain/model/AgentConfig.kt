package mayday.agents.domain.model

import java.time.Instant
import mayday.identity.domain.model.OrgRole

data class AgentConfig(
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
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** A fixed uuid in the 32 hex form of all ids. */
const val INTERNAL_AGENT_ID = "00000000000000000000000000000001"
