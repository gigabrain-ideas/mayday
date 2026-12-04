package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.Delivery
import mayday.organization.domain.model.OrgRole

@Serializable
data class AgentInputJson(
    val name: String,
    val description: String = "",
    val kind: AgentKind = AgentKind.EXTERNAL,
    val delivery: Delivery = Delivery.PUSH,
    val endpointUrl: String? = null,
    val actions: Set<AgentAction> = setOf(AgentAction.ANALYZE),
    val triggers: List<AgentTriggerJson> = emptyList(),
    val role: OrgRole = OrgRole.VIEWER,
    val enabled: Boolean = true,
    val instructions: String = "",
    val clientId: String? = null,
)

fun AgentInput.toJson() =
    AgentInputJson(
        name = name,
        description = description,
        kind = kind,
        delivery = delivery,
        endpointUrl = endpointUrl,
        actions = actions,
        triggers = triggers.map { it.toJson() },
        role = role,
        enabled = enabled,
        instructions = instructions,
        clientId = clientId,
    )

fun AgentInputJson.toDomain() =
    AgentInput(
        name = name,
        description = description,
        kind = kind,
        delivery = delivery,
        endpointUrl = endpointUrl,
        actions = actions,
        triggers = triggers.map { it.toDomain() },
        role = role,
        enabled = enabled,
        instructions = instructions,
        clientId = clientId,
    )
