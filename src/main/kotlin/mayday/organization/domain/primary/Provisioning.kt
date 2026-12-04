package mayday.organization.domain.primary

import mayday.organization.domain.model.DirectoryGroup
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.ProvisionedUser
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.User
import mayday.shared.domain.model.Page

/** SCIM 2.0 provisioning of users and groups (RFC 7644), and the links of teams to identity provider groups. */
interface Provisioning {
    fun requireScim()

    suspend fun users(
        attribute: String?,
        value: String?,
        startIndex: Int,
        count: Int,
    ): Page<User>

    suspend fun user(id: String): User

    suspend fun createUser(input: ProvisionedUser): User

    suspend fun updateUser(
        id: String,
        input: ProvisionedUser,
    ): User

    /** The user stays for the history of incidents. Mayday disables them and removes their SCIM groups. */
    suspend fun deleteUser(id: String)

    suspend fun groups(
        attribute: String?,
        value: String?,
        startIndex: Int,
        count: Int,
    ): Page<DirectoryGroup>

    suspend fun group(id: String): DirectoryGroup

    suspend fun members(group: DirectoryGroup): List<User>

    suspend fun createGroup(
        displayName: String,
        externalId: String?,
        memberIds: Set<String>,
    ): DirectoryGroup

    /** Changes name and externalId. When the key changes, users and team links move to the new key. */
    suspend fun updateGroup(
        id: String,
        displayName: String,
        externalId: String?,
    ): DirectoryGroup

    suspend fun changeMembers(
        id: String,
        add: Set<String> = emptySet(),
        remove: Set<String> = emptySet(),
        replace: Set<String>? = null,
    )

    suspend fun deleteGroup(id: String)

    suspend fun linkTeam(
        teamId: String,
        memberGroups: Set<String>,
        ownerGroups: Set<String>,
    ): Team
}
