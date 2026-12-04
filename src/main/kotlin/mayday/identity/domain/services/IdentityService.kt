package mayday.identity.domain.services

import mayday.AppSettings
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditParty
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.directory.domain.model.Team
import mayday.directory.domain.primary.Directory
import mayday.identity.domain.model.AgentIdentity
import mayday.identity.domain.model.Delegation
import mayday.identity.domain.model.IdentityClaims
import mayday.identity.domain.model.OrgRole
import mayday.identity.domain.model.Principal
import mayday.identity.domain.model.TeamMember
import mayday.identity.domain.model.TeamRole
import mayday.identity.domain.model.TokenScope
import mayday.identity.domain.model.User
import mayday.identity.domain.primary.Identity
import mayday.identity.domain.secondary.AgentIdentityLookup
import mayday.identity.domain.secondary.DelegationTokens
import mayday.identity.domain.secondary.TeamMembershipListener
import mayday.identity.domain.secondary.UserRepository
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
import org.springframework.stereotype.Service
import java.time.Clock

@Service
class IdentityService(
    private val users: UserRepository,
    private val directory: Directory,
    private val agents: AgentIdentityLookup,
    private val delegation: DelegationTokens,
    private val clock: Clock,
    app: AppSettings,
    private val policy: PolicyReader,
    private val audit: AuditTrail,
    @Lazy private val membership: TeamMembershipListener,
    private val groupSync: GroupSync,
) : Identity, OrgSettingListener {
    private val bootstrapAdmins = app.adminEmails

    override suspend fun user(id: String): User = users.get(id) ?: throw NotFound("User")
    override suspend fun list(query: String?, cursor: String?, limit: Int): Page<User> {
        val by = caller()
        val q = query?.trim()?.ifEmpty { null }
        if (!Access.isAdmin(by) && (q?.length ?: 0) < 2) throw Invalid("Continue typing a name or email")
        return users.list(q, cursor, limit.coerceIn(1, 500))
    }
    override suspend fun byIds(ids: Collection<String>): List<User> {
        if (ids.size > 500) throw Invalid("At most 500 user ids")
        return users.byIds(ids.toSet())
    }

    override suspend fun signIn(claims: IdentityClaims): Principal {
        if (claims.serviceAccount) agentOf(claims.client)?.let { agent ->
            return Principal(Actor(ActorKind.AGENT, agent.id, agent.name), null, agent.role, claims.scopes)
        }
        claims.integrationClient?.let { return Principal.integration(it) }
        claims.delegationId?.let { return delegated(claims, it) }
        val user = account(claims)
        val agent = agentOf(claims.client) ?: return principalForUser(user, claims.scopes).copy(credential = claims.credential)
        val scopes = (if (agentAdminAllowed(user)) claims.scopes else claims.scopes - TokenScope.ADMIN) - TokenScope.SCIM
        return Principal(Actor(ActorKind.AGENT, agent.id, agent.name, onBehalfOf = user.id), user, agent.role, scopes)
    }

    override suspend fun requireActive() {
        val by = caller()
        if (by.user?.let { users.get(it.id) }?.disabled == true) throw Forbidden("This account is disabled")
        if (by.actor.kind == ActorKind.AGENT && agents.find(by.actor.id)?.enabled == false) throw Unauthenticated("Agent is disabled")
    }

    private suspend fun agentOf(client: String?): AgentIdentity? {
        val agent = client?.let { agents.byClientId(it) } ?: return null
        if (!agent.enabled) throw Unauthenticated("Agent is disabled")
        return agent
    }

    private suspend fun delegated(claims: IdentityClaims, delegationId: String): Principal {
        val run = agents.delegatedRun(delegationId) ?: throw Unauthenticated("The run of this token is finished")
        val user = users.byExternalId(claims.externalId)?.takeIf { it.id == run.userId } ?: throw Unauthenticated("Invalid token")
        if (user.disabled) throw Forbidden("This account is disabled")
        if (!run.agent.enabled) throw Unauthenticated("Agent is disabled")
        val agent = run.agent
        return Principal(Actor(ActorKind.AGENT, agent.id, agent.name, onBehalfOf = user.id), user, agent.role, claims.scopes intersect Principal.DELEGATED, run.runId)
    }

    private suspend fun account(claims: IdentityClaims): User {
        val email = claims.email?.trim()?.lowercase()?.ifEmpty { null } ?: throw Unauthenticated("The token has no email")
        val name = claims.name?.trim().orEmpty()
        val existing = users.byExternalId(claims.externalId) ?: users.byEmail(email)?.also {
            if (it.externalId != null || !claims.emailVerified) throw Forbidden("An account with this email exists. Sign in with the identity that it uses, or ask an administrator.")
        }
        val user = if (existing != null) {
            existing.copy(externalId = claims.externalId, email = email, name = name.ifBlank { existing.name })
        } else {
            val role = if (email in bootstrapAdmins || users.count() == 0L) OrgRole.ADMIN else OrgRole.MEMBER
            User(Ids.new(), email, name.ifBlank { email.substringBefore('@') }, role, externalId = claims.externalId, createdAt = clock.instant())
        }
        if (user.disabled) throw Forbidden("This account is disabled")
        if (user != existing) users.save(user)
        if (existing == null) {
            audit.record(AuditCategory.IDENTITY, "user.provisioned", user.principalActor("sso_token"), user.target(),
                mapOf("role" to user.orgRole.name, "via" to "sso"))
        }
        return claims.groups?.let { groupSync.signedIn(user, it) } ?: user
    }

    @IsAdmin
    override suspend fun createUser(email: String, name: String, role: OrgRole): User {
        val by = caller()
        val normalized = email.trim().lowercase()
        if (!normalized.contains('@')) throw Invalid("A valid email is required")
        if (users.byEmail(normalized) != null) throw Conflict("A user with this email exists")
        return User(Ids.new(), normalized, name.ifBlank { normalized.substringBefore('@') }, role, createdAt = clock.instant())
            .also {
                users.save(it)
                audit.record(AuditCategory.IDENTITY, "user.created", by.audit(), it.target(), mapOf("email" to it.email, "role" to it.orgRole.name))
            }
    }

    @IsAdmin
    override suspend fun updateUser(
        id: String,
        name: String?,
        role: OrgRole?,
        teamsUpdate: Map<String, TeamRole>?,
        projectAdmin: Set<String>?,
        disabled: Boolean?,
    ): User {
        val by = caller()
        val u = user(id)
        if (teamsUpdate != null) {
            for ((teamId, role) in teamsUpdate) {
                val t = directory.teamOrNull(teamId)?.takeIf { it.id == teamId } ?: throw Invalid("Unknown team $teamId")
                requireManualChange(t, u.teams[teamId], role)
            }
            for ((teamId, role) in u.teams) {
                if (teamId !in teamsUpdate) directory.teamOrNull(teamId)?.takeIf { it.id == teamId }?.let { requireManualChange(it, role, null) }
            }
        }
        if (by.user?.id == id && (role != null && role != OrgRole.ADMIN || disabled == true)) {
            throw Conflict("You cannot remove your own administrator access")
        }
        return u.copy(
            name = name ?: u.name,
            orgRole = role ?: u.orgRole,
            teams = teamsUpdate ?: u.teams,
            projectAdmin = projectAdmin ?: u.projectAdmin,
            disabled = disabled ?: u.disabled,
        ).also { saved ->
            users.save(saved)
            (u.teams.keys - saved.teams.keys).forEach { membership.membershipRemoved(it, saved.id) }
            val changes = changes(u, saved)
            if (changes.isNotEmpty()) audit.record(AuditCategory.IDENTITY, "user.updated", by.audit(), saved.target(), changes, saved.teams.keys.toList())
        }
    }

    @CanRead
    override suspend fun teamMembers(teamId: String): List<TeamMember> {
        val t = directory.team(teamId)
        return users.byTeam(t.id).map { TeamMember(it.id, it.name, it.email, it.teams.getValue(t.id), t.membershipManaged || t.ownersManaged, it.disabled) }
            .sortedBy { it.name.lowercase() }
    }

    override suspend fun setTeamMember(teamId: String, userId: String, role: TeamRole?): User {
        val by = caller()
        val t = directory.team(teamId)
        if (!Access.isTeamAdmin(by, t.id, t.projectId)) throw Forbidden("Only team owners change the team members")
        val u = user(userId)
        requireManualChange(t, u.teams[t.id], role)
        val updated = u.copy(teams = if (role == null) u.teams - t.id else u.teams + (t.id to role))
        if (updated == u) return u
        users.save(updated)
        if (role == null && t.id in u.teams) membership.membershipRemoved(t.id, u.id)
        val action = when { role == null -> "team_member.removed"; t.id !in u.teams -> "team_member.added"; else -> "team_member.role_changed" }
        audit.record(AuditCategory.IDENTITY, action, by.audit(), updated.target(),
            buildMap { put("team", t.id); u.teams[t.id]?.let { put("from", it.name) }; role?.let { put("to", it.name) } }, listOf(t.id))
        return updated
    }

    private fun requireManualChange(t: Team, from: TeamRole?, to: TeamRole?) {
        if (from == to) return
        if (t.membershipManaged && (from == null || to == null)) throw Conflict("The identity provider manages the members of ${t.name}")
        if (t.ownersManaged && (from == TeamRole.ADMIN || to == TeamRole.ADMIN)) throw Conflict("The identity provider manages the owners of ${t.name}")
    }

    override fun principalForUser(user: User, scopes: Set<TokenScope>): Principal {
        if (user.disabled) throw Forbidden("This account is disabled")
        return Principal(Actor(ActorKind.USER, user.id, user.name), user, null, scopes)
    }

    override suspend fun delegate(agent: AgentIdentity, runId: String, scopes: Set<TokenScope>): Delegation? {
        val by = caller()
        val user = by.user ?: return null
        val credential = by.credential ?: return null
        return delegation.exchange(credential, scopes intersect by.scopes).also {
            audit.record(AuditCategory.TOKEN, "token.delegated", AuditActor(AuditParty("agent", agent.id, agent.name), user.auditParty(), runId = runId),
                AuditTarget("user", user.id, user.name), mapOf("scopes" to (scopes intersect by.scopes).lowercase()) + (it.expiresAt?.let { e -> mapOf("expiresAt" to e.toString()) } ?: emptyMap()))
        }
    }

    override suspend fun agentAdminOrgAllowed(): Boolean = policy.bool(Keys.AGENT_EXCHANGE_ADMIN, emptyList())

    /** When the organization stops allowing it, every opt-in ends. Administrators must opt in again after it is allowed again. */
    override suspend fun orgSettingChanged(key: String) {
        if (key != Keys.AGENT_EXCHANGE_ADMIN || agentAdminOrgAllowed()) return
        val cleared = users.withAgentAdmin()
        cleared.forEach { users.save(it.copy(allowAgentAdmin = false)) }
        if (cleared.isNotEmpty()) {
            audit.record(AuditCategory.IDENTITY, "agent_admin.cleared", AuditActor.system,
                details = mapOf("count" to cleared.size.toString(), "users" to cleared.joinToString(",") { it.id }))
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
            if (u.allowAgentAdmin != allow) audit.record(AuditCategory.IDENTITY, if (allow) "agent_admin.enabled" else "agent_admin.disabled", by.audit(), it.target())
        }
    }
}
