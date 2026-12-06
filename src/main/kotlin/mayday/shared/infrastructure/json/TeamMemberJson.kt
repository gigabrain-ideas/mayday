package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.organization.domain.model.Member
import mayday.organization.domain.model.TeamRole

@Serializable
data class TeamMemberJson(
    val userId: String,
    val name: String,
    val email: String,
    val role: TeamRole,
    val managed: Boolean,
    val disabled: Boolean = false,
    val agent: Boolean = false,
)

fun Member.toJson() =
    TeamMemberJson(
        userId = actor.ref,
        name = actor.name,
        email = email,
        role = role,
        managed = managed,
        disabled = disabled,
        agent = isAgent,
    )
