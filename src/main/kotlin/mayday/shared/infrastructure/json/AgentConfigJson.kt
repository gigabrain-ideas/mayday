package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.Delivery
import mayday.organization.domain.model.OrgRole

@Serializable
data class AgentConfigJson(
    val id: String,
    val name: String,
    val description: String = "",
    val kind: AgentKind,
    val delivery: Delivery = Delivery.PUSH,
    val endpointUrl: String? = null,
    val secretSealed: String = "",
    val actions: Set<AgentAction>,
    val triggers: List<AgentTriggerJson> = emptyList(),
    val role: OrgRole = OrgRole.VIEWER,
    val enabled: Boolean = true,
    val instructions: String = "",
    val clientId: String? = null,
    val createdAt: Ts,
    val updatedAt: Ts,
)

fun Agent.toJson() =
    AgentConfigJson(
        id = id,
        name = name,
        description = description,
        kind = kind,
        delivery = delivery,
        endpointUrl = endpointUrl,
        secretSealed = secretSealed,
        actions = actions,
        triggers = triggers.map { it.toJson() },
        role = role,
        enabled = enabled,
        instructions = instructions,
        clientId = clientId,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
