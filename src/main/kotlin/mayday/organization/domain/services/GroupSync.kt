package mayday.organization.domain.services

import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditParty
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.organization.domain.model.GroupSyncSettings
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.secondary.TeamMembershipListener
import mayday.organization.domain.secondary.UserRepository
import mayday.organization.domain.services.target
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import java.util.UUID

/** Keeps team membership equal to the groups of the identity provider, from sign-in claims and from SCIM. */
@Service
class GroupSync(
    private val users: UserRepository,
    private val directory: Organization,
    private val settings: GroupSyncSettings,
    private val audit: AuditTrail,
    @Lazy private val membership: TeamMembershipListener,
) {
    suspend fun signedIn(
        user: User,
        groups: Set<String>,
    ): User {
        if (user.idpGroups == groups) return user
        ensureTeams(groups.associateWith { null })
        val u = if (user.idpGroups == groups) user else user.copy(idpGroups = groups).also { users.save(it) }
        return reconcile(u, directory.teamsWithGroups())
    }

    /** Creates or names teams for groups that no team links to yet. [groups] maps a key to its display name, when known. */
    suspend fun ensureTeams(groups: Map<String, String?>) {
        if (groups.isEmpty()) return
        var linked = directory.teamsWithGroups()
        for ((key, name) in groups) {
            val team = linked.firstOrNull { key in it.groups }
            if (team != null) {
                if (name != null && name != key && team.name == key) directory.renameTeam(team.id, name)
                continue
            }
            if (!settings.autoCreate || !settings.matches(key, name)) continue
            val suffix = settings.ownerSuffix
            if (suffix.isNotEmpty() && key.endsWith(suffix) && key.length > suffix.length) {
                val base = key.removeSuffix(suffix)
                val baseTeam = linked.firstOrNull { base in it.memberGroups }
                if (baseTeam != null) {
                    directory.setTeamGroups(baseTeam.id, baseTeam.memberGroups, baseTeam.ownerGroups + key)
                } else {
                    create(base, setOf(base), setOf(key))
                }
            } else {
                create(name ?: key, setOf(key), emptySet())
            }
            linked = directory.teamsWithGroups()
        }
    }

    private suspend fun create(
        name: String,
        members: Set<String>,
        owners: Set<String>,
    ) = directory.createTeam(name, directory.freeAlertLabel(name), null, "Created from identity provider groups", members, owners).also {
        audit.record(
            AuditCategory.IDENTITY,
            "team.created_from_groups",
            IDP,
            AuditTarget("team", it.id, it.name),
            mapOf("memberGroups" to members.sorted().joinToString(","), "ownerGroups" to owners.sorted().joinToString(",")),
            listOf(it.id),
        )
    }

    /** Saves the groups of [user] and the team roles that they give in one step. [stored] is the user before the change of the groups. */
    suspend fun reconcile(
        user: User,
        teams: List<Team>,
        stored: User = user,
    ): User {
        val next = desired(user, teams)
        val u = user.copy(teams = next)
        if (u == stored) return u
        users.save(u)
        if (next == user.teams) return u
        (user.teams.keys - next.keys).forEach { membership.membershipRemoved(it, u.id) }
        audit.record(
            AuditCategory.IDENTITY,
            "team_roles.synced",
            IDP,
            u.target(),
            buildMap {
                val added = next.keys - user.teams.keys
                val removed = user.teams.keys - next.keys
                val changed = next.filter { (k, v) -> user.teams[k] != null && user.teams[k] != v }
                if (added.isNotEmpty()) put("teams.added", added.joinToString(",") { "$it:${next[it]}" })
                if (removed.isNotEmpty()) put("teams.removed", removed.joinToString(","))
                if (changed.isNotEmpty()) put("teams.changed", changed.entries.joinToString(",") { "${it.key}:${it.value}" })
            },
            (user.teams.keys + next.keys).toList(),
        )
        return u
    }

    suspend fun reconcileGroups(keys: Set<String>) {
        if (keys.isEmpty()) return
        val teams = directory.teamsWithGroups()
        users.withGroups(keys).forEach { reconcile(it, teams) }
    }

    suspend fun teamGroupsChanged(
        team: Team,
        before: Set<String>,
    ) {
        val teams = directory.teamsWithGroups()
        val affected = (users.byTeam(team.id) + users.withGroups(before + team.groups)).map { it.id }.toSet()
        affected.forEach { id -> users.get(id)?.let { reconcile(it, teams) } }
    }

    companion object {
        private val IDP = AuditActor(AuditParty("system", "identity-provider", "Identity provider"))

        /** Team roles that the groups of [user] give. Teams without links keep their manual membership. */
        fun desired(
            user: User,
            teams: List<Team>,
        ): Map<UUID, TeamRole> {
            val groups = user.groups
            val out = user.teams.toMutableMap()
            for (t in teams) {
                val owner = t.ownerGroups.any { it in groups }
                val member = owner || t.memberGroups.any { it in groups }
                if (t.membershipManaged) {
                    if (!member) {
                        out.remove(t.id)
                    } else {
                        out[t.id] =
                            when {
                                t.ownersManaged -> if (owner) TeamRole.ADMIN else TeamRole.MEMBER
                                else -> out[t.id] ?: TeamRole.MEMBER
                            }
                    }
                } else if (t.ownersManaged) {
                    if (owner) {
                        out[t.id] = TeamRole.ADMIN
                    } else if (out[t.id] == TeamRole.ADMIN) {
                        out[t.id] = TeamRole.MEMBER
                    }
                }
            }
            return out
        }
    }
}
