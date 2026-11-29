package mayday.agents.domain.model

import kotlinx.serialization.Serializable
import mayday.identity.domain.model.OrgRole
import mayday.shared.domain.model.Ts

@Serializable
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
    val createdAt: Ts,
    val updatedAt: Ts,
)

const val INTERNAL_AGENT_ID = "mayday"
