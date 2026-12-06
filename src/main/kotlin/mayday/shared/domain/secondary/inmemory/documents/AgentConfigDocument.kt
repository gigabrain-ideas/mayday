package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.Delivery
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.TeamRole
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class AgentConfigDocument(
    val id: Id,
    val name: String,
    val description: String = "",
    val kind: AgentKind,
    val delivery: Delivery = Delivery.PUSH,
    val endpointUrl: String? = null,
    val secretSealed: String = "",
    val actions: Set<AgentAction>,
    val triggers: List<AgentTriggerDocument> = emptyList(),
    val role: OrgRole = OrgRole.VIEWER,
    val enabled: Boolean = true,
    val instructions: String = "",
    val clientId: String? = null,
    val teams: Map<Id, TeamRole> = emptyMap(),
    val createdAt: Ts,
    val updatedAt: Ts,
)

fun Agent.toDocument() =
    AgentConfigDocument(
        id = id,
        name = name,
        description = description,
        kind = kind,
        delivery = delivery,
        endpointUrl = endpointUrl,
        secretSealed = secretSealed,
        actions = actions,
        triggers = triggers.map { it.toDocument() },
        role = role,
        enabled = enabled,
        instructions = instructions,
        clientId = clientId,
        teams = teams,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

fun AgentConfigDocument.toDomain() =
    Agent(
        id = id,
        name = name,
        description = description,
        kind = kind,
        delivery = delivery,
        endpointUrl = endpointUrl,
        secretSealed = secretSealed,
        actions = actions,
        triggers = triggers.map { it.toDomain() },
        role = role,
        enabled = enabled,
        instructions = instructions,
        clientId = clientId,
        teams = teams,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
