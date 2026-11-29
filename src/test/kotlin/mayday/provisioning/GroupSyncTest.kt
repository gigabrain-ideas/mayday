package mayday.provisioning

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import mayday.AppSettings
import mayday.TestApp
import mayday.adapters.memory.MemoryStore
import mayday.identity.TeamRole
import mayday.oncall.ScheduleInput
import mayday.oncall.ShiftUnit
import mayday.ports
import mayday.shared.domain.model.Conflict
import mayday.suspendTest

internal fun app(groups: GroupSyncSettings): Pair<TestApp, mayday.directory.ports.primary.Directory> = MemoryStore(null).ports().let {
    val directory = mayday.directory.domain.logic.DirectoryService(it.projects, it.teams, it.clock)
    TestApp.started(AppSettings(secretKey = "test-secret", adminEmails = setOf("admin@example.com"), groups = groups), it) to directory
}

class GroupSyncTest {
    @Test
    fun `sign-in groups create teams and keep the membership equal to the groups`() = suspendTest {
        val (a, directory) = app(GroupSyncSettings(autoCreate = true, filter = "^oncall-", ownerSuffix = "-owners"))
        val ana = a.identity.upsertSso("idp|ana", "ana@example.com", "Ana", setOf("oncall-payments", "oncall-payments-owners", "staff"))
        val team = directory.teams().single()
        assertEquals("oncall-payments", team.name)
        assertEquals(setOf("oncall-payments"), team.memberGroups)
        assertEquals(setOf("oncall-payments-owners"), team.ownerGroups)
        assertEquals(TeamRole.ADMIN, ana.teams[team.id])

        val ben = a.identity.upsertSso("idp|ben", "ben@example.com", "Ben", setOf("oncall-payments"))
        assertEquals(TeamRole.MEMBER, ben.teams[team.id])

        val anaAgain = a.identity.upsertSso("idp|ana", "ana@example.com", "Ana", setOf("oncall-payments"))
        assertEquals(TeamRole.MEMBER, anaAgain.teams[team.id])
        val anaGone = a.identity.upsertSso("idp|ana", "ana@example.com", "Ana", emptySet())
        assertNull(anaGone.teams[team.id])
    }

    @Test
    fun `unknown groups keep the membership and groups outside the filter create no team`() = suspendTest {
        val (a, directory) = app(GroupSyncSettings(autoCreate = true, filter = "^oncall-"))
        val u = a.identity.upsertSso("idp|u", "u@example.com", "U", setOf("oncall-sre", "all-staff"))
        val team = directory.teams().single()
        assertEquals("oncall-sre", team.slug)
        val same = a.identity.upsertSso("idp|u", "u@example.com", "U", null)
        assertEquals(u.teams, same.teams)
    }

    @Test
    fun `without auto-create only teams that an administrator linked follow the groups`() = suspendTest {
        val (a, directory) = app(GroupSyncSettings())
        val admin = a.identity.principalForUser(a.identity.upsertSso("idp|admin", "admin@example.com", "Admin"))
        a.identity.upsertSso("idp|u", "u@example.com", "U", setOf("8f1c-guid"))
        assertTrue(directory.teams().isEmpty())
        val team = directory.createTeam("SRE", "sre", null)
        a.provisioning.linkTeam(admin, team.id, setOf("8f1c-guid"), emptySet())
        assertEquals(TeamRole.MEMBER, a.ports.users.byEmail("u@example.com")!!.teams[team.id])
        a.provisioning.linkTeam(admin, team.id, emptySet(), emptySet())
        assertEquals(TeamRole.MEMBER, a.ports.users.byEmail("u@example.com")!!.teams[team.id], "unlinking keeps the members as manual members")
    }

    @Test
    fun `manual changes to members or owners that groups manage are a conflict`() = suspendTest {
        val (a, directory) = app(GroupSyncSettings())
        val admin = a.identity.principalForUser(a.identity.upsertSso("idp|admin", "admin@example.com", "Admin"))
        val u = a.identity.upsertSso("idp|u", "u@example.com", "U", setOf("members"))
        val v = a.identity.upsertSso("idp|v", "v@example.com", "V")
        val team = directory.createTeam("SRE", "sre", null)
        a.provisioning.linkTeam(admin, team.id, setOf("members"), emptySet())
        assertFailsWith<Conflict> { a.identity.setTeamMember(admin, team.id, v.id, TeamRole.MEMBER) }
        assertFailsWith<Conflict> { a.identity.setTeamMember(admin, team.id, u.id, null) }
        a.identity.setTeamMember(admin, team.id, u.id, TeamRole.ADMIN)
        a.provisioning.linkTeam(admin, team.id, setOf("members"), setOf("owners"))
        assertEquals(TeamRole.MEMBER, a.ports.users.get(u.id)!!.teams[team.id])
        assertFailsWith<Conflict> { a.identity.setTeamMember(admin, team.id, u.id, TeamRole.ADMIN) }
        assertFailsWith<Conflict> { a.identity.updateUser(admin, v.id, teamsUpdate = mapOf(team.id to TeamRole.MEMBER)) }
    }

    @Test
    fun `losing the group removes the person from on-call rotations`() = suspendTest {
        val (a, directory) = app(GroupSyncSettings(autoCreate = true))
        val admin = a.identity.principalForUser(a.identity.upsertSso("idp|admin", "admin@example.com", "Admin"))
        val u = a.identity.upsertSso("idp|u", "u@example.com", "U", setOf("sre"))
        val team = directory.teams().single()
        val s = a.onCall.create(admin, ScheduleInput(team.id, "Primary", rotationStart = Instant.now(), shiftUnit = ShiftUnit.DAYS, participants = listOf(u.id)))
        a.identity.upsertSso("idp|u", "u@example.com", "U", emptySet())
        assertTrue(a.onCall.schedule(admin, s.id).participants.isEmpty())
    }
}
