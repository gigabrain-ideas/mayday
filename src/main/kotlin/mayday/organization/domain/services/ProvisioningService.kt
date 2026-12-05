package mayday.organization.domain.services

import mayday.AppSettings
import mayday.organization.domain.model.DirectoryGroup
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.ProvisionedUser
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.Provisioning
import mayday.organization.domain.secondary.GroupRepository
import mayday.organization.domain.secondary.UserRepository
import mayday.organization.domain.services.Access
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Page
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

/** Use cases behind the SCIM 2.0 API (RFC 7644). Only an administrator's token with the SCIM scope calls them. */
@Service
class ProvisioningService(
    private val users: UserRepository,
    private val groups: GroupRepository,
    private val directory: Organization,
    private val sync: GroupSync,
    private val clock: Clock,
    app: AppSettings,
) : Provisioning {
    private val bootstrapAdmins = app.adminEmails

    override fun requireScim() {
        val by = caller()
        if (by.isAgent || !by.has(TokenScope.SCIM) ||
            by.role != OrgRole.ADMIN
        ) {
            throw Forbidden("SCIM needs an administrator token with the SCIM scope")
        }
    }

    // ---- users ----

    override suspend fun users(
        attribute: String?,
        value: String?,
        startIndex: Int,
        count: Int,
    ): Page<User> {
        val by = caller()
        requireScim()
        if (attribute != null) {
            val u =
                when (attribute.lowercase()) {
                    "username", "emails", "emails.value" -> users.byEmail(value.orEmpty().trim().lowercase())
                    "externalid" -> users.byScimExternalId(value.orEmpty())
                    "id" -> users.get(Ids.of(value.orEmpty(), "user id"))
                    else -> throw Invalid("Filtering by '$attribute' is not supported")
                }
            return Page(listOfNotNull(u), total = if (u == null) 0 else 1)
        }
        val wanted = startIndex - 1 + count
        val out = ArrayList<User>()
        var cursor: String? = null
        do {
            val page = users.list(null, cursor, 500)
            out += page.items
            cursor = page.nextCursor
        } while (cursor != null && out.size < wanted)
        return Page(out.drop(startIndex - 1).take(count), total = users.count())
    }

    override suspend fun user(id: UUID): User {
        val by = caller()
        requireScim()
        return users.get(id) ?: throw NotFound("User")
    }

    override suspend fun createUser(input: ProvisionedUser): User {
        val by = caller()
        requireScim()
        val email = email(input.email)
        if (users.byEmail(email) != null) throw Conflict("A user with this email exists")
        val role = if (email in bootstrapAdmins) OrgRole.ADMIN else OrgRole.MEMBER
        val u =
            User(
                Ids.new(),
                email,
                input.name.ifBlank { email.substringBefore('@') },
                role,
                disabled = !input.active,
                createdAt = clock.instant(),
                scimExternalId = input.externalId?.ifBlank { null },
            )
        users.save(u)
        return u
    }

    override suspend fun updateUser(
        id: UUID,
        input: ProvisionedUser,
    ): User {
        val by = caller()
        requireScim()
        val u = users.get(id) ?: throw NotFound("User")
        if (u.id == by.user?.id && !input.active) throw Conflict("You cannot deactivate the owner of this SCIM token")
        val next =
            u.copy(
                email = email(input.email),
                name = input.name.ifBlank { u.name },
                disabled = !input.active,
                scimExternalId = input.externalId?.ifBlank { null } ?: u.scimExternalId,
            )
        if (next != u) users.save(next)
        return next
    }

    override suspend fun deleteUser(id: UUID) {
        val by = caller()
        requireScim()
        val u = users.get(id) ?: throw NotFound("User")
        if (u.id == by.user?.id) throw Conflict("You cannot delete the owner of this SCIM token")
        val next = u.copy(disabled = true, scimGroups = emptySet())
        users.save(next)
        sync.reconcile(next, directory.teamsWithGroups())
    }

    // ---- groups ----

    override suspend fun groups(
        attribute: String?,
        value: String?,
        startIndex: Int,
        count: Int,
    ): Page<DirectoryGroup> {
        val by = caller()
        requireScim()
        val all = groups.list().sortedBy { it.displayName.lowercase() }
        val filtered =
            when (attribute?.lowercase()) {
                null -> all
                "displayname" -> all.filter { it.displayName == value }
                "externalid" -> all.filter { it.externalId == value }
                "id" -> value?.let { Ids.of(it, "group id") }.let { id -> all.filter { it.id == id } }
                else -> throw Invalid("Filtering by '$attribute' is not supported")
            }
        return Page(filtered.drop(startIndex - 1).take(count), total = filtered.size.toLong())
    }

    override suspend fun group(id: UUID): DirectoryGroup {
        val by = caller()
        requireScim()
        return groups.get(id) ?: throw NotFound("Group")
    }

    override suspend fun members(group: DirectoryGroup): List<User> =
        users.withGroups(setOf(group.key)).filter { group.key in it.scimGroups }

    override suspend fun createGroup(
        displayName: String,
        externalId: String?,
        memberIds: Set<UUID>,
    ): DirectoryGroup {
        val by = caller()
        requireScim()
        if (displayName.isBlank()) throw Invalid("displayName is required")
        val now = clock.instant()
        val g = DirectoryGroup(Ids.new(), displayName.trim(), externalId?.trim()?.ifEmpty { null }, now, now)
        if (groups.list().any { it.key == g.key }) throw Conflict("A group with this key exists")
        groups.save(g)
        sync.ensureTeams(mapOf(g.key to g.displayName))
        setMembers(g, memberIds)
        return g
    }

    override suspend fun updateGroup(
        id: UUID,
        displayName: String,
        externalId: String?,
    ): DirectoryGroup {
        val by = caller()
        requireScim()
        val g = groups.get(id) ?: throw NotFound("Group")
        if (displayName.isBlank()) throw Invalid("displayName is required")
        val next = g.copy(displayName = displayName.trim(), externalId = externalId?.trim()?.ifEmpty { null }, updatedAt = clock.instant())
        if (next.key != g.key) {
            if (groups.list().any { it.id != g.id && it.key == next.key }) throw Conflict("A group with this key exists")
            for (u in members(g)) users.save(u.copy(scimGroups = u.scimGroups - g.key + next.key))
            for (t in directory.teamsWithGroups().filter { g.key in it.groups }) {
                directory.setTeamGroups(t.id, t.memberGroups.swap(g.key, next.key), t.ownerGroups.swap(g.key, next.key))
            }
        }
        groups.save(next)
        sync.ensureTeams(mapOf(next.key to next.displayName))
        return next
    }

    override suspend fun changeMembers(
        id: UUID,
        add: Set<UUID>,
        remove: Set<UUID>,
        replace: Set<UUID>?,
    ) {
        val by = caller()
        requireScim()
        val g = groups.get(id) ?: throw NotFound("Group")
        val current = members(g).map { it.id }.toSet()
        setMembers(g, (replace ?: current) + add - remove)
    }

    override suspend fun deleteGroup(id: UUID) {
        val by = caller()
        requireScim()
        val g = groups.get(id) ?: throw NotFound("Group")
        setMembers(g, emptySet())
        groups.delete(g.id)
    }

    private suspend fun setMembers(
        g: DirectoryGroup,
        wanted: Set<UUID>,
    ) {
        val current = members(g).associateBy { it.id }
        val changed = ArrayList<User>()
        for (uid in wanted - current.keys) {
            val u = users.get(uid) ?: throw Invalid("Unknown member $uid")
            changed += u.copy(scimGroups = u.scimGroups + g.key).also { users.save(it) }
        }
        for ((uid, u) in current) {
            if (uid !in wanted) changed += u.copy(scimGroups = u.scimGroups - g.key).also { users.save(it) }
        }
        if (changed.isEmpty()) return
        val teams = directory.teamsWithGroups()
        changed.forEach { sync.reconcile(it, teams) }
    }

    // ---- team links (administrators, from the web interface or gRPC) ----

    @IsAdmin
    override suspend fun linkTeam(
        teamId: UUID,
        memberGroups: Set<String>,
        ownerGroups: Set<String>,
    ): Team {
        val before = directory.team(teamId)
        val after = directory.setTeamGroups(before.id, memberGroups, ownerGroups)
        sync.teamGroupsChanged(after, before.groups)
        return after
    }

    private fun email(raw: String): String {
        val e = raw.trim().lowercase()
        if (!e.contains('@')) throw Invalid("userName or a primary email must be an email address")
        return e
    }

    private fun Set<String>.swap(
        old: String,
        new: String,
    ) = if (old in this) this - old + new else this
}
