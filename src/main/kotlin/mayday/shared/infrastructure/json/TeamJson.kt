package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamPermissions

@Serializable
data class TeamJson(
    val id: Id,
    val alertLabel: String,
    val name: String,
    val projectId: OptionalId = null,
    val description: String = "",
    val createdAt: Ts,
    val memberGroups: Set<String> = emptySet(),
    val ownerGroups: Set<String> = emptySet(),
    val canManageMembers: Boolean? = null,
    val canManageOnCall: Boolean? = null,
)

fun Team.toJson(can: TeamPermissions? = null) =
    TeamJson(
        id = id,
        alertLabel = alertLabel,
        name = name,
        projectId = projectId,
        description = description,
        createdAt = createdAt,
        memberGroups = memberGroups,
        ownerGroups = ownerGroups,
        canManageMembers = can?.manageMembers,
        canManageOnCall = can?.manageOnCall,
    )
