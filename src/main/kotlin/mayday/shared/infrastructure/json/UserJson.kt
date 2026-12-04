package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.User

@Serializable
data class UserJson(
    val id: String,
    val email: String,
    val name: String,
    val orgRole: OrgRole = OrgRole.MEMBER,
    val teams: Map<String, TeamRole> = emptyMap(),
    val projectAdmin: Set<String> = emptySet(),
    val externalId: String? = null,
    val disabled: Boolean = false,
    val createdAt: Ts,
    val allowAgentAdmin: Boolean = false,
    val scimGroups: Set<String> = emptySet(),
    val scimExternalId: String? = null,
)

fun User.toJson() =
    UserJson(
        id = id,
        email = email,
        name = name,
        orgRole = orgRole,
        teams = teams,
        projectAdmin = projectAdmin,
        externalId = externalId,
        disabled = disabled,
        createdAt = createdAt,
        allowAgentAdmin = allowAgentAdmin,
        scimGroups = scimGroups,
        scimExternalId = scimExternalId,
    )
