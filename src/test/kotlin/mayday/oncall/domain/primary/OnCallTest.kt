package mayday.oncall.domain.primary

import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import mayday.identity.domain.primary.Identity
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ShiftUnit

@ComponentTest
class OnCallTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var onCall: OnCallSchedules
    @Autowired private lateinit var identity: Identity
    private val oncall get() = onCall
    private val now = Instant.now().truncatedTo(ChronoUnit.HOURS)

    private suspend fun schedule() = oncall.create(f.lead, ScheduleInput(f.team.id, "Primary", "UTC", now.minus(Duration.ofDays(1)), 1, ShiftUnit.WEEKS,
        listOf(f.teamAdminUser.id, f.memberUser.id)))

    @Test
    fun `only team owners create and change schedules`() = suspendTest {
        assertFailsWith<Forbidden> { oncall.create(f.member, ScheduleInput(f.team.id, "Mine", rotationStart = now)) }
        assertFailsWith<Forbidden> { oncall.create(f.lead, ScheduleInput(f.other.id, "Not mine", rotationStart = now)) }
        val s = schedule()
        assertEquals(f.teamAdminUser.id, oncall.onCall(f.viewer, listOf("checkout"), null).single().userId)
        assertFailsWith<Forbidden> { oncall.delete(f.member, s.id) }
        oncall.update(f.admin, s.id, ScheduleInput(name = "Primary 2", rotationStart = s.rotationStart, participants = s.participants), s.version)
        assertFailsWith<Conflict> { oncall.update(f.lead, s.id, ScheduleInput(name = "stale", rotationStart = now), s.version) }
    }

    @Test
    fun `schedules reject people outside the team, bad zones and bad lengths`() = suspendTest {
        assertFailsWith<Invalid> { oncall.create(f.lead, ScheduleInput(f.team.id, "X", rotationStart = now, participants = listOf(f.viewerUser.id))) }
        assertFailsWith<Invalid> { oncall.create(f.lead, ScheduleInput(f.team.id, "X", "Mars/Olympus", now)) }
        assertFailsWith<Invalid> { oncall.create(f.lead, ScheduleInput(f.team.id, "X", rotationStart = now, shiftLength = 0)) }
        assertFailsWith<Invalid> { oncall.create(f.lead, ScheduleInput(f.team.id, "X", rotationStart = now, participants = listOf(f.memberUser.id, f.memberUser.id))) }
    }

    @Test
    fun `a member covers for the owner with an override for a set period`() = suspendTest {
        val s = schedule()
        val o = oncall.createOverride(f.member, OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofDays(2)), "Lead is sick"))
        val current = oncall.onCall(f.viewer, listOf(f.team.id), now.plus(Duration.ofHours(1))).single()
        assertEquals(f.memberUser.id, current.userId)
        assertEquals(o.id, current.overrideId)
        assertEquals(now.plus(Duration.ofDays(2)), current.until)
        assertEquals(f.teamAdminUser.id, oncall.onCall(f.viewer, listOf(f.team.id), now.plus(Duration.ofDays(3))).single().userId)
    }

    @Test
    fun `members add only themselves, owners add any team member`() = suspendTest {
        val s = schedule()
        assertFailsWith<Forbidden> { oncall.createOverride(f.member, OverrideInput(s.id, f.teamAdminUser.id, now, now.plus(Duration.ofHours(4)))) }
        assertFailsWith<Forbidden> { oncall.createOverride(f.viewer, OverrideInput(s.id, f.viewerUser.id, now, now.plus(Duration.ofHours(4)))) }
        val o = oncall.createOverride(f.lead, OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofHours(4))))
        assertTrue(oncall.overrides(f.viewer, s.id, now, now.plus(Duration.ofDays(1))).any { it.id == o.id })
        assertFailsWith<Invalid> { oncall.createOverride(f.admin, OverrideInput(s.id, f.viewerUser.id, now, now.plus(Duration.ofHours(4)))) }
    }

    @Test
    fun `overrides must end after they start, end in the future and be at most a year long`() = suspendTest {
        val s = schedule()
        assertFailsWith<Invalid> { oncall.createOverride(f.lead, OverrideInput(s.id, f.memberUser.id, now, now)) }
        assertFailsWith<Invalid> { oncall.createOverride(f.lead, OverrideInput(s.id, f.memberUser.id, now.minus(Duration.ofDays(3)), now.minus(Duration.ofDays(2)))) }
        assertFailsWith<Invalid> { oncall.createOverride(f.lead, OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofDays(400)))) }
    }

    @Test
    fun `only the owner or the person who covers removes an override`() = suspendTest {
        val s = schedule()
        val byLead = oncall.createOverride(f.lead, OverrideInput(s.id, f.teamAdminUser.id, now, now.plus(Duration.ofHours(2))))
        assertFailsWith<Forbidden> { oncall.deleteOverride(f.member, byLead.id) }
        val mine = oncall.createOverride(f.member, OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofHours(2))))
        oncall.deleteOverride(f.member, mine.id)
        oncall.deleteOverride(f.lead, byLead.id)
        assertTrue(oncall.overrides(f.viewer, s.id, now, now.plus(Duration.ofDays(1))).isEmpty())
    }

    @Test
    fun `a person who leaves the team leaves the rotation and their future overrides end`() = suspendTest {
        val s = schedule()
        oncall.createOverride(f.member, OverrideInput(s.id, f.memberUser.id, now.plus(Duration.ofDays(1)), now.plus(Duration.ofDays(2))))
        identity.setTeamMember(f.lead, f.team.id, f.memberUser.id, null)
        assertEquals(listOf(f.teamAdminUser.id), oncall.schedule(f.viewer, s.id).participants)
        assertTrue(oncall.overrides(f.viewer, s.id, now, now.plus(Duration.ofDays(30))).isEmpty())
    }

    @Test
    fun `the shift window is limited`() = suspendTest {
        val s = schedule()
        assertFailsWith<Invalid> { oncall.shifts(f.viewer, s.id, now, now.plus(Duration.ofDays(94))) }
        assertFailsWith<Invalid> { oncall.shifts(f.viewer, s.id, now, now) }
        assertEquals(2, oncall.shifts(f.viewer, s.id, now, now.plus(Duration.ofDays(7))).size)
    }
}
