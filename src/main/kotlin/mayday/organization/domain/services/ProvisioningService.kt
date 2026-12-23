package mayday.organization.domain.services

import mayday.AppSettings
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.organization.domain.model.DirectoryGroup
import mayday.organization.domain.model.GroupEdit
import mayday.organization.domain.model.GroupFilter
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.ProvisionedUser
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.model.UserFilter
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
    private val audit: AuditTrail,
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
        filter: UserFilter?,
        startIndex: Int,
        count: Int,
    ): Page<User> {
        requireScim()
        if (filter != null) {
            val u =
                when (filter) {
                    is UserFilter.ByEmail -> users.byEmail(filter.email.trim().lowercase())
                    is UserFilter.ByExternalId -> users.byScimExternalId(filter.externalId)
                    is UserFilter.ById -> users.get(filter.id)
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
        requireScim()
        return users.get(id) ?: throw NotFound("User")
    }

    override suspend fun createUser(input: ProvisionedUser): User {
        val by = caller()
        requireScim()
        val email = email(input.email)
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
        requireUnique(u)
        users.save(u)
        audit.record(
            AuditCategory.IDENTITY,
            "user.created",
            by.audit(),
            u.target(),
            mapOf("email" to u.email, "role" to u.orgRole.name),
        )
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
        if (next == u) return u
        requireUnique(next, before = u)
        users.save(next)
        recordUpdate(by, u, next)
        return next
    }

    override suspend fun deleteUser(id: UUID) {
        val by = caller()
        requireScim()
        val u = users.get(id) ?: throw NotFound("User")
        if (u.id == by.user?.id) throw Conflict("You cannot delete the owner of this SCIM token")
        val next = u.copy(disabled = true, scimGroups = emptySet())
        users.save(next)
        recordUpdate(by, u, next)
        sync.reconcile(next, directory.teamsWithGroups())
    }

    private suspend fun requireUnique(
        u: User,
        before: User? = null,
    ) {
        if (users.byEmail(u.email).let { it != null && it.id != u.id }) throw Conflict("A user with this email exists")
        if (u.scimExternalId == before?.scimExternalId) return
        if (u.scimExternalId?.let { users.byScimExternalId(it) }.let { it != null && it.id != u.id }) {
            throw Conflict("A user with this externalId exists")
        }
    }

    private suspend fun recordUpdate(
        by: Principal,
        before: User,
        after: User,
    ) {
        val changes = changes(before, after)
        if (changes.isEmpty()) return
        audit.record(AuditCategory.IDENTITY, "user.updated", by.audit(), after.target(), changes, after.teams.keys.toList())
    }

    // ---- groups ----

    override suspend fun groups(
        filter: GroupFilter?,
        startIndex: Int,
        count: Int,
    ): Page<DirectoryGroup> {
        requireScim()
        val all = groups.list().sortedBy { it.displayName.lowercase() }
        val filtered =
            when (filter) {
                null -> all
                is GroupFilter.ByDisplayName -> all.filter { it.displayName == filter.displayName }
                is GroupFilter.ByExternalId -> all.filter { it.externalId == filter.externalId }
                is GroupFilter.ById -> all.filter { it.id == filter.id }
            }
        return Page(filtered.drop(startIndex - 1).take(count), total = filtered.size.toLong())
    }

    override suspend fun group(id: UUID): DirectoryGroup {
        requireScim()
        return groups.get(id) ?: throw NotFound("Group")
    }

    override suspend fun members(group: DirectoryGroup): List<User> {
        requireScim()
        return users.withGroups(setOf(group.key)).filter { group.key in it.scimGroups }
    }

    override suspend fun createGroup(
        displayName: String,
        externalId: String?,
        memberIds: Set<UUID>,
    ): DirectoryGroup {
        requireScim()
        if (displayName.isBlank()) throw Invalid("displayName is required")
        val now = clock.instant()
        val g = DirectoryGroup(Ids.new(), displayName.trim(), externalId?.trim()?.ifEmpty { null }, now, now)
        if (groups.list().any { it.key == g.key }) throw Conflict("A group with this key exists")
        requireKnown(memberIds)
        groups.save(g)
        sync.ensureTeams(mapOf(g.key to g.displayName))
        editMembers(g, added = memberIds)
        return g
    }

    override suspend fun changeGroup(
        id: UUID,
        edits: List<GroupEdit>,
    ): DirectoryGroup {
        requireScim()
        val g = groups.get(id) ?: throw NotFound("Group")
        var next = g
        var added = emptySet<UUID>()
        var removed = emptySet<UUID>()
        var replace = false
        for (edit in edits) {
            when (edit) {
                is GroupEdit.Rename -> {
                    if (edit.displayName.isBlank()) throw Invalid("displayName is required")
                    next = next.copy(displayName = edit.displayName.trim(), updatedAt = clock.instant())
                }

                is GroupEdit.SetExternalId -> {
                    next = next.copy(externalId = edit.externalId?.trim()?.ifEmpty { null }, updatedAt = clock.instant())
                }

                is GroupEdit.AddMembers -> {
                    requireKnown(edit.ids)
                    added = added + edit.ids
                    removed = removed - edit.ids
                }

                is GroupEdit.RemoveMembers -> {
                    added = added - edit.ids
                    removed = removed + edit.ids
                }

                is GroupEdit.ReplaceMembers -> {
                    requireKnown(edit.ids)
                    added = edit.ids
                    removed = emptySet()
                    replace = true
                }
            }
        }
        if (next.key != g.key && groups.list().any { it.id != g.id && it.key == next.key }) {
            throw Conflict("A group with this key exists")
        }
        if (edits.any { it is GroupEdit.Rename || it is GroupEdit.SetExternalId }) save(g, next)
        if (replace || added.isNotEmpty() || removed.isNotEmpty()) editMembers(next, added, removed, replace)
        return next
    }

    private suspend fun save(
        g: DirectoryGroup,
        next: DirectoryGroup,
    ) {
        if (next.key != g.key) {
            for (u in members(g)) users.save(u.copy(scimGroups = u.scimGroups - g.key + next.key))
            for (t in directory.teamsWithGroups().filter { g.key in it.groups }) {
                directory.setTeamGroups(t.id, t.memberGroups.swap(g.key, next.key), t.ownerGroups.swap(g.key, next.key))
            }
        }
        groups.save(next)
        sync.ensureTeams(mapOf(next.key to next.displayName))
    }

    private suspend fun requireKnown(memberIds: Set<UUID>) {
        val unknown = memberIds - users.byIds(memberIds).map { it.id }.toSet()
        if (unknown.isNotEmpty()) throw Invalid("Unknown member ${unknown.first()}")
    }

    override suspend fun deleteGroup(id: UUID) {
        requireScim()
        val g = groups.get(id) ?: throw NotFound("Group")
        editMembers(g, replace = true)
        groups.delete(g.id)
    }

    /** Adds and removes only the named people. [replace] also removes each member that [added] does not name. */
    private suspend fun editMembers(
        g: DirectoryGroup,
        added: Set<UUID> = emptySet(),
        removed: Set<UUID> = emptySet(),
        replace: Boolean = false,
    ) {
        val current = members(g).map { it.id }.toSet()
        val leaving = if (replace) current - added else removed intersect current
        val changed = (added - current) + leaving
        if (changed.isEmpty()) return
        val teams = directory.teamsWithGroups()
        for (id in changed) {
            val u = users.byIds(setOf(id)).firstOrNull() ?: throw Invalid("Unknown member $id")
            val scimGroups = if (id in added) u.scimGroups + g.key else u.scimGroups - g.key
            sync.reconcile(u.copy(scimGroups = scimGroups), teams, stored = u)
        }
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
