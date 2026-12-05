package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.organization.domain.model.Team
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class TeamDocument(
    val id: Id,
    val alertLabel: String,
    val name: String,
    val projectId: Id? = null,
    val description: String = "",
    val createdAt: Ts,
    val memberGroups: Set<String> = emptySet(),
    val ownerGroups: Set<String> = emptySet(),
)

fun Team.toDocument() =
    TeamDocument(
        id = id,
        alertLabel = alertLabel,
        name = name,
        projectId = projectId,
        description = description,
        createdAt = createdAt,
        memberGroups = memberGroups,
        ownerGroups = ownerGroups,
    )

fun TeamDocument.toDomain() =
    Team(
        id = id,
        alertLabel = alertLabel,
        name = name,
        projectId = projectId,
        description = description,
        createdAt = createdAt,
        memberGroups = memberGroups,
        ownerGroups = ownerGroups,
    )
