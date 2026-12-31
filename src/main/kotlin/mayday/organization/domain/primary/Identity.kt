package mayday.organization.domain.primary

import mayday.organization.domain.model.AgentIdentity
import mayday.organization.domain.model.CallerPermissions
import mayday.organization.domain.model.Delegation
import mayday.organization.domain.model.Member
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamPermissions
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.shared.domain.model.Page
import org.springframework.security.oauth2.jwt.Jwt
import java.util.UUID

/** Users, team membership and the principals that requests run as. The identity provider owns credentials. */
interface Identity {
    suspend fun user(id: UUID): User

    /**
     * Administrators browse the directory. Everyone else finds a person with [query] of at least 2 characters.
     * With [ids], the answer is these people and there is no search.
     */
    suspend fun list(
        query: String?,
        cursor: String?,
        limit: Int,
        ids: Collection<UUID> = emptyList(),
    ): Page<User>

    suspend fun byIds(ids: Collection<UUID>): List<User>

    /**
     * The principal of a verified access token. A person's account is found or created. An account found only by email is linked when it
     * never signed in and the identity provider verified the email: otherwise anybody who can put an email in a token would sign in as that person.
     */
    suspend fun signIn(jwt: Jwt): Principal

    /**
     * The principal of the person with [email]. A chat product confirmed that email and vouches for it. The person needs an account, reads and
     * writes with their own rights, and never administers.
     */
    suspend fun principalForChat(email: String): Principal

    /**
     * The principal of [agent] in its run [runId]. With [onBehalfOf] it has the rights of that person, never to administer. Without it, the
     * agent has its own role and team roles. A person who is disabled or unknown is refused: the agent never falls back to its own rights.
     */
    suspend fun principalForRun(
        agent: AgentIdentity,
        runId: UUID,
        onBehalfOf: UUID?,
    ): Principal

    /**
     * Refuses a caller that may not read, whose token expired, or whose account or agent an administrator disabled after the sign-in.
     * Long-lived calls check it again and again.
     */
    suspend fun requireLiveAccess()

    /** What the caller can do. Each value comes from the rule that the write calls enforce. */
    fun permissions(): CallerPermissions

    fun permissions(team: Team): TeamPermissions

    suspend fun createUser(
        email: String,
        name: String,
        role: OrgRole,
    ): User

    suspend fun updateUser(
        id: UUID,
        name: String? = null,
        role: OrgRole? = null,
        teamsUpdate: Map<UUID, TeamRole>? = null,
        projectAdmin: Set<UUID>? = null,
        disabled: Boolean? = null,
    ): User

    /** The people and the agents of the team. */
    suspend fun teamMembers(teamId: UUID): List<Member>

    /**
     * The team lead adds, removes and promotes members: people and agents ([memberId] is a user id or an agent id). [role] null removes the member
     * and returns null. Groups of the identity provider win over manual changes to people.
     */
    suspend fun setTeamMember(
        teamId: UUID,
        memberId: UUID,
        role: TeamRole?,
    ): Member?

    fun principalForUser(
        user: User,
        scopes: Set<TokenScope> = Principal.ALL,
    ): Principal

    /**
     * A token for [agent] to act for the person [by] during [runId], with [scopes] and never more than the person has. Null when the request
     * carries no exchangeable credential.
     */
    suspend fun delegate(
        agent: AgentIdentity,
        runId: UUID,
        scopes: Set<TokenScope>,
    ): Delegation?

    suspend fun agentAdminOrgAllowed(): Boolean

    /** Only the person, with their own token, changes this. Agents never do, also not on behalf of the person. */
    suspend fun setAgentAdmin(allow: Boolean): User
}
