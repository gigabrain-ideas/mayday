package mayday.identity.domain.primary

import mayday.directory.domain.model.Team
import mayday.identity.domain.model.DirectoryGroup
import mayday.identity.domain.model.Listing
import mayday.identity.domain.model.Principal
import mayday.identity.domain.model.ProvisionedUser
import mayday.identity.domain.model.User

/** SCIM 2.0 provisioning of users and groups (RFC 7644), and the links of teams to identity provider groups. */
interface Provisioning {
    fun requireScim(by: Principal)

    suspend fun users(by: Principal, attribute: String?, value: String?, startIndex: Int, count: Int): Listing<User>

    suspend fun user(by: Principal, id: String): User

    suspend fun createUser(by: Principal, input: ProvisionedUser): User

    suspend fun updateUser(by: Principal, id: String, input: ProvisionedUser): User

    /** The user stays for the history of incidents. Mayday disables them and removes their SCIM groups. */
    suspend fun deleteUser(by: Principal, id: String)

    suspend fun groups(by: Principal, attribute: String?, value: String?, startIndex: Int, count: Int): Listing<DirectoryGroup>

    suspend fun group(by: Principal, id: String): DirectoryGroup

    suspend fun members(group: DirectoryGroup): List<User>

    suspend fun createGroup(by: Principal, displayName: String, externalId: String?, memberIds: Set<String>): DirectoryGroup

    /** Changes name and externalId. When the key changes, users and team links move to the new key. */
    suspend fun updateGroup(by: Principal, id: String, displayName: String, externalId: String?): DirectoryGroup

    suspend fun changeMembers(by: Principal, id: String, add: Set<String> = emptySet(), remove: Set<String> = emptySet(), replace: Set<String>? = null)

    suspend fun deleteGroup(by: Principal, id: String)

    suspend fun linkTeam(by: Principal, teamId: String, memberGroups: Set<String>, ownerGroups: Set<String>): Team
}
