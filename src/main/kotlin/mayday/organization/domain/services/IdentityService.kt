package mayday.organization.domain.services

import mayday.AppSettings
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditParty
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.primary.record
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
import mayday.organization.domain.model.client
import mayday.organization.domain.model.displayName
import mayday.organization.domain.model.email
import mayday.organization.domain.model.emailVerified
import mayday.organization.domain.model.externalId
import mayday.organization.domain.model.groups
import mayday.organization.domain.model.integrationClient
import mayday.organization.domain.model.scopes
import mayday.organization.domain.model.serviceAccount
import mayday.organization.domain.primary.Access
import mayday.organization.domain.primary.CallerToken
import mayday.organization.domain.primary.CanRead
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.IsAdmin
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.audit
import mayday.organization.domain.primary.auditParty
import mayday.organization.domain.primary.caller
import mayday.organization.domain.primary.target
import mayday.organization.domain.secondary.AgentIdentityLookup
import mayday.organization.domain.secondary.DelegationTokens
import mayday.organization.domain.secondary.TeamMembershipListener
import mayday.organization.domain.secondary.UserRepository
import mayday.policy.domain.model.Keys
import mayday.policy.domain.primary.PolicyReader
import mayday.policy.domain.secondary.OrgSettingListener
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Page
import mayday.shared.domain.model.Unauthenticated
import org.springframework.context.annotation.Lazy
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

@Service
class IdentityService(
    private val users: UserRepository,
    private val directory: Organization,
    @Lazy private val agents: AgentIdentityLookup,
    private val delegation: DelegationTokens,
    private val clock: Clock,
    app: AppSettings,
    private val policy: PolicyReader,
    private val audit: AuditTrail,
    @Lazy private val membership: TeamMembershipListener,
    private val groupSync: GroupSync,
) : Identity,
    OrgSettingListener {
    private val bootstrapAdmins = app.adminEmails
    private val groupsClaim = app.groups.claim

    override suspend fun user(id: UUID): User = users.get(id) ?: throw NotFound("User")

    @CanRead
    override suspend fun list(
        query: String?,
        cursor: String?,
        limit: Int,
        ids: Collection<UUID>,
    ): Page<User> {
        if (ids.isNotEmpty()) return Page(byIds(ids))
        val by = caller()
        val q = query?.trim()?.ifEmpty { null }
        if (!Access.isAdmin(by) && (q?.length ?: 0) < 2) throw Invalid("Continue typing a name or email")
        return users.list(q, cursor, limit.coerceIn(1, 500))
    }

    override suspend fun byIds(ids: Collection<UUID>): List<User> {
        if (ids.size > 500) throw Invalid("At most 500 user ids")
        return users.byIds(ids.toSet())
    }

    override suspend fun signIn(jwt: Jwt): Principal {
        if (jwt.serviceAccount) {
            agentOf(jwt.client)?.let { return alone(it, jwt.scopes) }
        }
        jwt.integrationClient?.let { return Principal.integration(it) }
        if (delegation.issued(jwt)) return delegated(jwt, jwt.id ?: throw Unauthenticated("Invalid token"))
        val user = account(jwt)
        val agent = agentOf(jwt.client) ?: return principalForUser(user, jwt.scopes)
        val scopes = (if (agentAdminAllowed(user)) jwt.scopes else jwt.scopes - TokenScope.ADMIN) - TokenScope.SCIM
        return forPerson(agent, user, scopes)
    }

    override suspend fun principalForChat(email: String): Principal =
        principalForUser(
            users.byEmail(email.trim().lowercase()) ?: throw Forbidden("Sign in to Mayday one time with $email first."),
            Principal.DELEGATED,
        )

    override suspend fun principalForRun(
        agent: AgentIdentity,
        runId: UUID,
        onBehalfOf: UUID?,
    ): Principal =
        if (onBehalfOf == null) {
            alone(agent, agent.role.agentScopes(), runId)
        } else {
            forPerson(agent, user(onBehalfOf), Principal.DELEGATED, runId)
        }

    /** The agent acts with its own identity: its role and its team roles. */
    private fun alone(
        agent: AgentIdentity,
        scopes: Set<TokenScope>,
        runId: UUID? = null,
    ) = Principal(Actor.Agent(agent.id, agent.name), null, agent.role, scopes, runId, agent.teams)

    /** The agent acts for [user], whose rights apply. */
    private fun forPerson(
        agent: AgentIdentity,
        user: User,
        scopes: Set<TokenScope>,
        runId: UUID? = null,
    ): Principal {
        if (user.disabled) throw Forbidden("This account is disabled")
        return Principal(Actor.Agent(agent.id, agent.name, onBehalfOf = user.id), user, agent.role, scopes, runId)
    }

    /** The token scopes of an agent that acts on its own in a run. */
    private fun OrgRole.agentScopes(): Set<TokenScope> =
        when (this) {
            OrgRole.VIEWER -> setOf(TokenScope.READ)
            OrgRole.MEMBER -> setOf(TokenScope.READ, TokenScope.WRITE)
            OrgRole.ADMIN -> Principal.ALL
        }

    @CanRead
    override suspend fun requireLiveAccess() {
        (SecurityContextHolder.getContext().authentication as? CallerToken)?.requireUnexpired(clock.instant())
        val by = caller()
        if (by.user?.let { users.get(it.id) }?.disabled == true) throw Forbidden("This account is disabled")
        if (by.actor is Actor.Agent && agents.find(by.actor.id)?.enabled != true) throw Unauthenticated("Agent is disabled or deleted")
        if (by.runId?.let { agents.runActive(it) } == false) throw Unauthenticated("The run of this token is finished")
    }

    private suspend fun agentOf(client: String?): AgentIdentity? {
        val agent = client?.let { agents.byClientId(it) } ?: return null
        if (!agent.enabled) throw Unauthenticated("Agent is disabled")
        return agent
    }

    private suspend fun delegated(
        claims: Jwt,
        delegationId: String,
    ): Principal {
        val run = agents.delegatedRun(delegationId) ?: throw Unauthenticated("The run of this token is finished")
        val user = users.byExternalId(claims.externalId)?.takeIf { it.id == run.userId } ?: throw Unauthenticated("Invalid token")
        if (!run.agent.enabled) throw Unauthenticated("Agent is disabled")
        return forPerson(run.agent, user, claims.scopes intersect Principal.DELEGATED, run.runId)
    }

    private suspend fun account(claims: Jwt): User {
        val email =
            claims.email
                ?.trim()
                ?.lowercase()
                ?.ifEmpty { null } ?: throw Unauthenticated("The token has no email")
        val name = claims.displayName?.trim().orEmpty()
        val existing =
            users.byExternalId(claims.externalId) ?: users.byEmail(email)?.also {
                if (it.externalId != null ||
                    !claims.emailVerified
                ) {
                    throw Forbidden("An account with this email exists. Sign in with the identity that it uses, or ask an administrator.")
                }
            }
        val user =
            if (existing != null) {
                existing.copy(externalId = claims.externalId, email = email, name = name.ifBlank { existing.name })
            } else {
                val role = if (email in bootstrapAdmins || users.count() == 0L) OrgRole.ADMIN else OrgRole.MEMBER
                User(
                    Ids.new(),
                    email,
                    name.ifBlank { email.substringBefore('@') },
                    role,
                    externalId = claims.externalId,
                    createdAt = clock.instant(),
                )
            }
        if (user.disabled) throw Forbidden("This account is disabled")
        if (user != existing) users.save(user)
        if (existing == null) {
            audit.record(
                AuditCategory.IDENTITY,
                "user.provisioned",
                user.principalActor("sso_token"),
                user.target(),
                mapOf("role" to user.orgRole.name, "via" to "sso"),
            )
        }
        return groups(claims.claims, groupsClaim)?.let { groupSync.signedIn(user, it) } ?: user
    }

    @IsAdmin
    override suspend fun createUser(
        email: String,
        name: String,
        role: OrgRole,
    ): User {
        val by = caller()
        val normalized = email.trim().lowercase()
        if (!normalized.contains('@')) throw Invalid("A valid email is required")
        if (users.byEmail(normalized) != null) throw Conflict("A user with this email exists")
        return User(Ids.new(), normalized, name.ifBlank { normalized.substringBefore('@') }, role, createdAt = clock.instant())
            .also {
                users.save(it)
                audit.record(
                    AuditCategory.IDENTITY,
                    "user.created",
                    by.audit(),
                    it.target(),
                    mapOf(
                        "email" to it.email,
                        "role" to it.orgRole.name,
                    ),
                )
            }
    }

    @IsAdmin
    override suspend fun updateUser(
        id: UUID,
        name: String?,
        role: OrgRole?,
        teamsUpdate: Map<UUID, TeamRole>?,
        projectAdmin: Set<UUID>?,
        disabled: Boolean?,
    ): User {
        val by = caller()
        val u = user(id)
        if (teamsUpdate != null) {
            for ((teamId, role) in teamsUpdate) {
                val t = directory.teamOrNull(teamId) ?: throw Invalid("Unknown team $teamId")
                requireManualChange(t, u.teams[teamId], role)
            }
            for ((teamId, role) in u.teams) {
                if (teamId !in
                    teamsUpdate
                ) {
                    directory.teamOrNull(teamId)?.let { requireManualChange(it, role, null) }
                }
            }
        }
        if ((by.user?.id == id) && ((role != null && role != OrgRole.ADMIN) || (disabled == true))) {
            throw Conflict("You cannot remove your own administrator access")
        }
        return u
            .copy(
                name = name ?: u.name,
                orgRole = role ?: u.orgRole,
                teams = teamsUpdate ?: u.teams,
                projectAdmin = projectAdmin ?: u.projectAdmin,
                disabled = disabled ?: u.disabled,
            ).also { saved ->
                users.save(saved)
                (u.teams.keys - saved.teams.keys).forEach { membership.membershipRemoved(it, saved.id) }
                val changes = changes(u, saved)
                if (changes.isNotEmpty()) {
                    audit.record(
                        AuditCategory.IDENTITY,
                        "user.updated",
                        by.audit(),
                        saved.target(),
                        changes,
                        saved.teams.keys.toList(),
                    )
                }
            }
    }

    @CanRead
    override suspend fun teamMembers(teamId: UUID): List<Member> {
        val t = directory.team(teamId)
        val managed = t.membershipManaged || t.ownersManaged
        val people =
            users.byTeam(t.id).map {
                Member.of(it.teams.getValue(t.id), t.id, Actor.User(it.id, it.name), it.email, managed, it.disabled)
            }
        val bots =
            agents.byTeam(t.id).map {
                Member.of(it.teams.getValue(t.id), t.id, Actor.Agent(it.id, it.name), disabled = !it.enabled)
            }
        return (people + bots).sortedBy { it.actor.name.lowercase() }
    }

    override fun permissions(): CallerPermissions = caller().let { CallerPermissions(Access.canWrite(it), Access.isAdmin(it)) }

    override fun permissions(team: Team): TeamPermissions =
        caller().let { TeamPermissions(managesMembers(it, team), Access.managesOnCall(it, team)) }

    private fun managesMembers(
        by: Principal,
        team: Team,
    ) = Access.isTeamAdmin(by, team.id, team.projectId)

    override suspend fun setTeamMember(
        teamId: UUID,
        memberId: UUID,
        role: TeamRole?,
    ): Member? {
        val by = caller()
        val t = directory.team(teamId)
        if (!managesMembers(by, t)) throw Forbidden("Only the team lead changes the team members")
        val u = users.get(memberId) ?: return setAgentMember(by, t, memberId, role)
        requireManualChange(t, u.teams[t.id], role)
        val updated = u.copy(teams = if (role == null) u.teams - t.id else u.teams + (t.id to role))
        if (updated == u) return role?.let { Member.of(it, t.id, Actor.User(u.id, u.name), u.email) }
        users.save(updated)
        if (role == null && t.id in u.teams) membership.membershipRemoved(t.id, u.id)
        val action =
            when {
                role == null -> "team_member.removed"
                t.id !in u.teams -> "team_member.added"
                else -> "team_member.role_changed"
            }
        audit.record(
            AuditCategory.IDENTITY,
            action,
            by.audit(),
            updated.target(),
            buildMap {
                put("team", t.id.toString())
                u.teams[t.id]?.let { put("from", it.name) }
                role?.let { put("to", it.name) }
            },
            listOf(t.id),
        )
        return role?.let { Member.of(it, t.id, Actor.User(u.id, u.name), u.email) }
    }

    /** Agents join teams by hand only: identity provider groups hold people. */
    private suspend fun setAgentMember(
        by: Principal,
        t: Team,
        agentId: UUID,
        role: TeamRole?,
    ): Member? {
        val before = agents.find(agentId) ?: throw NotFound("Member")
        if (before.teams[t.id] == role) return role?.let { Member.of(it, t.id, Actor.Agent(before.id, before.name)) }
        val after = agents.setTeam(agentId, t.id, role)
        if (role == null) membership.membershipRemoved(t.id, agentId)
        val action =
            when {
                role == null -> "team_member.removed"
                t.id !in before.teams -> "team_member.added"
                else -> "team_member.role_changed"
            }
        audit.record(
            AuditCategory.IDENTITY,
            action,
            by.audit(),
            AuditTarget("agent", after.id, after.name),
            buildMap {
                put("team", t.id.toString())
                before.teams[t.id]?.let { put("from", it.name) }
                role?.let { put("to", it.name) }
            },
            listOf(t.id),
        )
        return role?.let { Member.of(it, t.id, Actor.Agent(after.id, after.name)) }
    }

    private fun requireManualChange(
        t: Team,
        from: TeamRole?,
        to: TeamRole?,
    ) {
        if (from == to) return
        if (t.membershipManaged && (from == null || to == null)) throw Conflict("The identity provider manages the members of ${t.name}")
        if (t.ownersManaged &&
            (from == TeamRole.ADMIN || to == TeamRole.ADMIN)
        ) {
            throw Conflict("The identity provider manages the owners of ${t.name}")
        }
    }

    override fun principalForUser(
        user: User,
        scopes: Set<TokenScope>,
    ): Principal {
        if (user.disabled) throw Forbidden("This account is disabled")
        return Principal(Actor.User(user.id, user.name), user, null, scopes)
    }

    override suspend fun delegate(
        agent: AgentIdentity,
        runId: UUID,
        scopes: Set<TokenScope>,
    ): Delegation? {
        val by = caller()
        if (by.actor.kind != ActorKind.USER) return null
        val user = by.user ?: return null
        return delegation.exchange(scopes intersect by.scopes)?.also {
            audit.record(
                AuditCategory.TOKEN,
                "token.delegated",
                AuditActor(AuditParty("agent", agent.id, agent.name), user.auditParty(), runId = runId),
                AuditTarget("user", user.id, user.name),
                mapOf("scopes" to (scopes intersect by.scopes).lowercase()) +
                    (it.expiresAt?.let { e -> mapOf("expiresAt" to e.toString()) } ?: emptyMap()),
            )
        }
    }

    override suspend fun agentAdminOrgAllowed(): Boolean = policy.bool(Keys.AGENT_EXCHANGE_ADMIN, emptyList())

    /** When the organization stops allowing it, every opt-in ends. Administrators must opt in again after it is allowed again. */
    override suspend fun orgSettingChanged(key: String) {
        if (key != Keys.AGENT_EXCHANGE_ADMIN || agentAdminOrgAllowed()) return
        val cleared = users.withAgentAdmin()
        cleared.forEach { users.save(it.copy(allowAgentAdmin = false)) }
        if (cleared.isNotEmpty()) {
            audit.record(
                AuditCategory.IDENTITY,
                "agent_admin.cleared",
                AuditActor.system,
                details = mapOf("count" to cleared.size.toString(), "users" to cleared.joinToString(",") { it.id.toString() }),
            )
        }
    }

    private suspend fun agentAdminAllowed(user: User) = user.allowAgentAdmin && agentAdminOrgAllowed()

    override suspend fun setAgentAdmin(allow: Boolean): User {
        val by = caller()
        val self = by.user ?: throw Forbidden("Only users have this setting")
        if (by.isAgent) throw Forbidden("Agents cannot change this setting")
        val u = user(self.id)
        if (allow) {
            if (!Access.isAdmin(by)) throw Forbidden("Only administrators can let agents keep the admin scope")
            if (!agentAdminOrgAllowed()) throw Forbidden("The organization does not allow admin rights through token exchange")
        }
        return u.copy(allowAgentAdmin = allow).also {
            users.save(it)
            if (u.allowAgentAdmin !=
                allow
            ) {
                audit.record(
                    AuditCategory.IDENTITY,
                    if (allow) "agent_admin.enabled" else "agent_admin.disabled",
                    by.audit(),
                    it.target(),
                )
            }
        }
    }
}
