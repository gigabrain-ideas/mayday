package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.User
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class UserDocument(
    val id: Id,
    val email: String,
    val name: String,
    val orgRole: OrgRole = OrgRole.MEMBER,
    val teams: Map<Id, TeamRole> = emptyMap(),
    val projectAdmin: Set<Id> = emptySet(),
    val externalId: String? = null,
    val disabled: Boolean = false,
    val createdAt: Ts,
    val allowAgentAdmin: Boolean = false,
    val idpGroups: Set<String> = emptySet(),
    val scimGroups: Set<String> = emptySet(),
    val scimExternalId: String? = null,
)

fun User.toDocument() =
    UserDocument(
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
        idpGroups = idpGroups,
        scimGroups = scimGroups,
        scimExternalId = scimExternalId,
    )

fun UserDocument.toDomain() =
    User(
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
        idpGroups = idpGroups,
        scimGroups = scimGroups,
        scimExternalId = scimExternalId,
    )
