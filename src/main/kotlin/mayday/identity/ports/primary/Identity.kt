package mayday.identity.ports.primary

import mayday.identity.domain.model.AgentIdentity
import mayday.identity.domain.model.ApiToken
import mayday.identity.domain.model.IssuedToken
import mayday.identity.domain.model.OrgRole
import mayday.identity.domain.model.OwnerKind
import mayday.identity.domain.model.Principal
import mayday.identity.domain.model.TeamMember
import mayday.identity.domain.model.TeamRole
import mayday.identity.domain.model.TokenScope
import mayday.identity.domain.model.User
import mayday.audit.domain.model.AuditActor
import mayday.shared.domain.model.Page
import java.time.Duration

/** Users, team membership, API tokens and the principals that requests run as. */
interface Identity {
    suspend fun user(id: String): User

    /** Administrators browse the directory. Everyone else finds a person with [query] of at least 2 characters. */
    suspend fun list(by: Principal, query: String?, cursor: String?, limit: Int): Page<User>

    suspend fun byIds(ids: Collection<String>): List<User>

    /**
     * Find or create the user for a verified SSO login. An account found only by email is linked when it never signed in and the
     * identity provider verified the email ([emailVerified]). Otherwise anybody who can put an email in a token would sign in as that person.
     */
    suspend fun upsertSso(externalId: String, email: String, name: String, groups: Set<String>? = null, emailVerified: Boolean = false): User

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

    suspend fun issueToken(by: Principal, name: String, scopes: Set<TokenScope>, ttl: Duration?): IssuedToken

    suspend fun issueAgentToken(agentId: String, name: String, scopes: Set<TokenScope>, by: AuditActor = AuditActor.system): IssuedToken

    suspend fun tokensOf(kind: OwnerKind, ownerId: String): List<ApiToken>

    suspend fun revokeToken(by: Principal, id: String)

    suspend fun revokeAgentTokens(agentId: String, by: AuditActor = AuditActor.system)

    fun principalForUser(user: User, scopes: Set<TokenScope> = Principal.ALL): Principal

    /** Resolve an opaque API token (mdy_...) or a delegated token (JWS) to a principal. */
    suspend fun authenticate(bearer: String): Principal

    /**
     * Mint an on-behalf-of token: the agent acts with the RBAC of [user]. The token is short-lived and bound to a run.
     */
    suspend fun delegate(user: User, agent: AgentIdentity, runId: String?, ttl: Duration, scopes: Set<TokenScope>): String

    /** RFC 8693 style exchange: an agent presents its own token and a user's token and receives a delegated token. */
    suspend fun exchange(subject: Principal, actor: Principal, ttl: Duration): String

    suspend fun agentAdminOrgAllowed(): Boolean

    /** Only the person, in their own session or token, changes this. Agents never do, also not on behalf of the person. */
    suspend fun setAgentAdmin(by: Principal, allow: Boolean): User
}
