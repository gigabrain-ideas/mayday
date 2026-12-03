package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.identity.domain.model.TeamMember
import mayday.identity.domain.model.TeamRole

@Serializable
data class TeamMemberJson(
    val userId: String,
    val name: String,
    val email: String,
    val role: TeamRole,
    val managed: Boolean,
    val disabled: Boolean = false,
)

fun TeamMember.toJson() = TeamMemberJson(userId = userId, name = name, email = email, role = role, managed = managed, disabled = disabled)
