package mayday.agents.domain.model

import kotlinx.serialization.Serializable
import mayday.identity.domain.model.OrgRole

@Serializable
data class AgentInput(
    val name: String,
    val description: String = "",
    val kind: AgentKind = AgentKind.EXTERNAL,
    val delivery: Delivery = Delivery.PUSH,
    val endpointUrl: String? = null,
    val actions: Set<AgentAction> = setOf(AgentAction.ANALYZE),
    val triggers: List<AgentTrigger> = emptyList(),
    val role: OrgRole = OrgRole.VIEWER,
    val enabled: Boolean = true,
    val instructions: String = "",
)
