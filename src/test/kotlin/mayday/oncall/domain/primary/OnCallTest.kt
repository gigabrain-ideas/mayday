package mayday.oncall.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.services.asCaller
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ShiftUnit
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.primary.ScheduleQueries
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@ComponentTest
class OnCallTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var onCall: OnCallSchedules
    @Autowired private lateinit var onCallQ: ScheduleQueries
    @Autowired private lateinit var identity: Identity
    private val oncall get() = onCall
    private val now = Instant.now().truncatedTo(ChronoUnit.HOURS)

    private suspend fun schedule() = asCaller(f.lead) { oncall.create(ScheduleInput(listOf(f.team.id), "Primary", "UTC", now.minus(Duration.ofDays(1)), 1, ShiftUnit.WEEKS,
        listOf(f.teamAdminUser.id, f.memberUser.id))) }

    @Test
    fun `only team owners create and change schedules`() = suspendTest {
        assertFailsWith<Forbidden> { asCaller(f.member) { oncall.create(ScheduleInput(listOf(f.team.id), "Mine", rotationStart = now)) } }
        assertFailsWith<Forbidden> { asCaller(f.lead) { oncall.create(ScheduleInput(listOf(f.other.id), "Not mine", rotationStart = now)) } }
        val s = schedule()
        assertEquals(f.teamAdminUser.id, asCaller(f.viewer) { oncall.onCall(listOf("checkout"), null) }.single().userId)
        assertFailsWith<Forbidden> { asCaller(f.member) { oncall.delete(s.id) } }
        asCaller(f.admin) { oncall.update(s.id, ScheduleInput(name = "Primary 2", rotationStart = s.rotationStart, participants = s.participants), s.version) }
        assertFailsWith<Conflict> { asCaller(f.lead) { oncall.update(s.id, ScheduleInput(name = "stale", rotationStart = now), s.version) } }
    }

    @Test
    fun `a schedule of two teams needs a lead of each team and serves both`() = suspendTest {
        val input = ScheduleInput(listOf(f.team.id, f.other.id), "Shared", "UTC", now.minus(Duration.ofDays(1)), participants = listOf(f.teamAdminUser.id))
        assertFailsWith<Forbidden> { asCaller(f.lead) { oncall.create(input) } }
        val s = asCaller(f.admin) { oncall.create(input) }
        assertEquals(listOf(f.team.id, f.other.id), s.teamIds)
        assertEquals(f.teamAdminUser.id, asCaller(f.viewer) { oncall.onCall(listOf("sre"), null) }.single { it.scheduleId == s.id }.userId)
        assertFailsWith<Forbidden> { asCaller(f.lead) { oncall.update(s.id, ScheduleInput(name = "Mine", rotationStart = s.rotationStart, participants = s.participants), s.version) } }
    }

    @Test
    fun `schedules reject people outside the team, bad zones and bad lengths`() = suspendTest {
        assertFailsWith<Invalid> { asCaller(f.lead) { oncall.create(ScheduleInput(listOf(f.team.id), "X", rotationStart = now, participants = listOf(f.viewerUser.id))) } }
        assertFailsWith<Invalid> { asCaller(f.lead) { oncall.create(ScheduleInput(listOf(f.team.id), "X", "Mars/Olympus", now)) } }
        assertFailsWith<Invalid> { asCaller(f.lead) { oncall.create(ScheduleInput(listOf(f.team.id), "X", rotationStart = now, shiftLength = 0)) } }
        assertFailsWith<Invalid> { asCaller(f.lead) { oncall.create(ScheduleInput(listOf(f.team.id), "X", rotationStart = now, participants = listOf(f.memberUser.id, f.memberUser.id))) } }
    }

    @Test
    fun `a member covers for the owner with an override for a set period`() = suspendTest {
        val s = schedule()
        val o = asCaller(f.member) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofDays(2)), "Lead is sick")) }
        val current = asCaller(f.viewer) { oncall.onCall(listOf(f.team.id), now.plus(Duration.ofHours(1))) }.single()
        assertEquals(f.memberUser.id, current.userId)
        assertEquals(o.id, current.overrideId)
        assertEquals(now.plus(Duration.ofDays(2)), current.until)
        assertEquals(f.teamAdminUser.id, asCaller(f.viewer) { oncall.onCall(listOf(f.team.id), now.plus(Duration.ofDays(3))) }.single().userId)
    }

    @Test
    fun `members add only themselves, owners add any team member`() = suspendTest {
        val s = schedule()
        assertFailsWith<Forbidden> { asCaller(f.member) { oncall.createOverride(OverrideInput(s.id, f.teamAdminUser.id, now, now.plus(Duration.ofHours(4)))) } }
        assertFailsWith<Forbidden> { asCaller(f.viewer) { oncall.createOverride(OverrideInput(s.id, f.viewerUser.id, now, now.plus(Duration.ofHours(4)))) } }
        val o = asCaller(f.lead) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofHours(4)))) }
        assertTrue(asCaller(f.viewer) { onCallQ.overrides(s.id, now, now.plus(Duration.ofDays(1))) }.any { it.id == o.id })
        assertFailsWith<Invalid> { asCaller(f.admin) { oncall.createOverride(OverrideInput(s.id, f.viewerUser.id, now, now.plus(Duration.ofHours(4)))) } }
    }

    @Test
    fun `overrides must end after they start, end in the future and be at most a year long`() = suspendTest {
        val s = schedule()
        assertFailsWith<Invalid> { asCaller(f.lead) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now)) } }
        assertFailsWith<Invalid> { asCaller(f.lead) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now.minus(Duration.ofDays(3)), now.minus(Duration.ofDays(2)))) } }
        assertFailsWith<Invalid> { asCaller(f.lead) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofDays(400)))) } }
    }

    @Test
    fun `only the owner or the person who covers removes an override`() = suspendTest {
        val s = schedule()
        val byLead = asCaller(f.lead) { oncall.createOverride(OverrideInput(s.id, f.teamAdminUser.id, now, now.plus(Duration.ofHours(2)))) }
        assertFailsWith<Forbidden> { asCaller(f.member) { oncall.deleteOverride(byLead.id) } }
        val mine = asCaller(f.member) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofHours(2)))) }
        asCaller(f.member) { oncall.deleteOverride(mine.id) }
        asCaller(f.lead) { oncall.deleteOverride(byLead.id) }
        assertTrue(asCaller(f.viewer) { onCallQ.overrides(s.id, now, now.plus(Duration.ofDays(1))) }.isEmpty())
    }

    @Test
    fun `a person who leaves the team leaves the rotation and their future overrides end`() = suspendTest {
        val s = schedule()
        asCaller(f.member) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now.plus(Duration.ofDays(1)), now.plus(Duration.ofDays(2)))) }
        asCaller(f.lead) { identity.setTeamMember(f.team.id, f.memberUser.id, null) }
        assertEquals(listOf(f.teamAdminUser.id), asCaller(f.viewer) { onCallQ.schedule(s.id) }.participants)
        assertTrue(asCaller(f.viewer) { onCallQ.overrides(s.id, now, now.plus(Duration.ofDays(30))) }.isEmpty())
    }

    @Test
    fun `the shift window is limited`() = suspendTest {
        val s = schedule()
        assertFailsWith<Invalid> { asCaller(f.viewer) { oncall.shifts(s.id, now, now.plus(Duration.ofDays(94))) } }
        assertFailsWith<Invalid> { asCaller(f.viewer) { oncall.shifts(s.id, now, now) } }
        assertEquals(2, asCaller(f.viewer) { oncall.shifts(s.id, now, now.plus(Duration.ofDays(7))) }.size)
    }
}
