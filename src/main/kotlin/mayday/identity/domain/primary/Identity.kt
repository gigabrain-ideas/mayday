package mayday.identity.domain.primary

import mayday.identity.domain.model.AgentIdentity
import mayday.identity.domain.model.Delegation
import mayday.identity.domain.model.IdentityClaims
import mayday.identity.domain.model.OrgRole
import mayday.identity.domain.model.Principal
import mayday.identity.domain.model.TeamMember
import mayday.identity.domain.model.TeamRole
import mayday.identity.domain.model.TokenScope
import mayday.identity.domain.model.User
import mayday.shared.domain.model.Page

/** Users, team membership and the principals that requests run as. The identity provider owns credentials. */
interface Identity {
    suspend fun user(id: String): User

    /** Administrators browse the directory. Everyone else finds a person with [query] of at least 2 characters. */
    suspend fun list(by: Principal, query: String?, cursor: String?, limit: Int): Page<User>

    suspend fun byIds(ids: Collection<String>): List<User>

    /**
     * The principal of a verified access token. A person's account is found or created. An account found only by email is linked when it
     * never signed in and the identity provider verified the email: otherwise anybody who can put an email in a token would sign in as that person.
     */
    suspend fun signIn(claims: IdentityClaims): Principal

    suspend fun createUser(by: Principal, email: String, name: String, role: OrgRole): User

    suspend fun updateUser(
        by: Principal,
        id: String,
        name: String? = null,
        role: OrgRole? = null,
        teamsUpdate: Map<String, TeamRole>? = null,
        projectAdmin: Set<String>? = null,
        disabled: Boolean? = null,
    ): User

    suspend fun teamMembers(by: Principal, teamId: String): List<TeamMember>

    /** Team owners add, remove and promote members. [role] null removes the member. Groups of the identity provider win over manual changes. */
    suspend fun setTeamMember(by: Principal, teamId: String, userId: String, role: TeamRole?): User

    fun principalForUser(user: User, scopes: Set<TokenScope> = Principal.ALL): Principal

    /**
     * A token for [agent] to act for the person [by] during [runId], with [scopes] and never more than the person has. Null when the request
     * carries no exchangeable credential.
     */
    suspend fun delegate(by: Principal, agent: AgentIdentity, runId: String, scopes: Set<TokenScope>): Delegation?

    suspend fun agentAdminOrgAllowed(): Boolean

    /** Only the person, with their own token, changes this. Agents never do, also not on behalf of the person. */
    suspend fun setAgentAdmin(by: Principal, allow: Boolean): User
}
