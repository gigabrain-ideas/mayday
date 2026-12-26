package mayday.organization.domain.services

import mayday.audit.domain.primary.AuditTrail
import mayday.organization.domain.model.GroupSyncSettings
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamGroups
import mayday.organization.domain.secondary.TeamMembershipListener
import mayday.organization.domain.secondary.TeamRepository
import mayday.shared.domain.model.Unavailable
import mayday.shared.domain.secondary.inmemory.MemoryStore
import mayday.suspendTest
import java.time.Clock
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A team and its identity provider groups are saved together: a refused group link leaves no half change. */
class TeamGroupLinkTest {
    private val store = MemoryStore(null)

    /** The store refuses every team that has identity provider groups. */
    private val refusingGroups =
        object : TeamRepository by store.teams {
            override suspend fun save(team: Team) =
                if (team.groups.isEmpty()) store.teams.save(team) else throw Unavailable("The database is busy. Try again.")
        }
    private val directory = OrganizationService(store.projects, refusingGroups)
    private val changes = TeamDirectory(directory, refusingGroups, Clock.systemUTC())
    private val sync =
        GroupSync(
            store.users,
            changes,
            GroupSyncSettings(),
            AuditTrail.none,
            object : TeamMembershipListener {
                override suspend fun membershipRemoved(
                    teamId: UUID,
                    memberId: UUID,
                ) = Unit
            },
        )
    private val organization = OrganizationAdminService(store.projects, refusingGroups, directory, changes, sync, Clock.systemUTC())
    private val groups = TeamGroups(setOf("sre-people"))

    @Test
    fun `an administrator creates a team with a group, the store refuses the group, and there is no team`() =
        suspendTest {
            assertFailsWith<Unavailable> { organization.createTeam("SRE", null, null, groups = groups) }
            assertEquals(emptyList(), directory.teams())
        }

    @Test
    fun `an administrator renames a team and links a group, the store refuses the group, and the team keeps its name`() =
        suspendTest {
            val team = organization.createTeam("SRE", null, null)
            assertFailsWith<Unavailable> { organization.updateTeam(team.id, "Platform", null, null, groups = groups) }
            assertEquals(listOf(team), directory.teams())
        }
}
