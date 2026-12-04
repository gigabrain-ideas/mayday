package mayday.organization.domain.model

import java.time.Instant
import mayday.policy.domain.model.Keys

data class User(
    val id: String,
    val email: String,
    val name: String,
    val orgRole: OrgRole = OrgRole.MEMBER,
    val teams: Map<String, TeamRole> = emptyMap(),
    val projectAdmin: Set<String> = emptySet(),
    val externalId: String? = null,
    val disabled: Boolean = false,
    val createdAt: Instant,
    /** The user lets agents keep the admin scope in token exchange. Works only when the organization allows it. */
    val allowAgentAdmin: Boolean = false,
    /** Groups from the groups claim of the last sign-in. */
    val idpGroups: Set<String> = emptySet(),
    /** Keys of the SCIM groups that contain the user. */
    val scimGroups: Set<String> = emptySet(),
    /** The externalId that the SCIM client gave the user. */
    val scimExternalId: String? = null,
) {
    val groups: Set<String> get() = idpGroups + scimGroups
}
