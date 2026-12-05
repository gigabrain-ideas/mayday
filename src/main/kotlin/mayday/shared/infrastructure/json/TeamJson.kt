package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.organization.domain.model.Team

@Serializable
data class TeamJson(
    val id: String,
    val alertLabel: String,
    val name: String,
    val projectId: String? = null,
    val description: String = "",
    val createdAt: Ts,
    val memberGroups: Set<String> = emptySet(),
    val ownerGroups: Set<String> = emptySet(),
)

fun Team.toJson() =
    TeamJson(
        id = id,
        alertLabel = alertLabel,
        name = name,
        projectId = projectId,
        description = description,
        createdAt = createdAt,
        memberGroups = memberGroups,
        ownerGroups = ownerGroups,
    )
