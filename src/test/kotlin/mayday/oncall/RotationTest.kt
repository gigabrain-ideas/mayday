package mayday.oncall

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import mayday.oncall.domain.logic.Rotation
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.ShiftUnit

class RotationTest {
    private val t0 = Instant.parse("2026-01-05T09:00:00Z")
    private fun schedule(unit: ShiftUnit, length: Int = 1, zone: String = "UTC", start: Instant = t0, people: List<String> = listOf("a", "b", "c")) =
        Schedule("s", "t", "Primary", zone, start, length, unit, people, createdAt = t0, updatedAt = t0)

    @Test
    fun `a weekly rotation hands off every week in participant order and wraps`() {
        val s = schedule(ShiftUnit.WEEKS)
        val shifts = Rotation.shifts(s, t0, t0.plus(Duration.ofDays(28)))
        assertEquals(listOf("a", "b", "c", "a"), shifts.map { it.userId })
        assertEquals(t0.plus(Duration.ofDays(7)), shifts[0].endsAt)
    }

    @Test
    fun `nobody is on call before the rotation starts`() {
        val s = schedule(ShiftUnit.DAYS)
        val shifts = Rotation.shifts(s, t0.minus(Duration.ofHours(5)), t0.plus(Duration.ofHours(1)))
        assertNull(shifts.first().userId)
        assertEquals(t0, shifts.first().endsAt)
        assertEquals("a", shifts.last().userId)
    }

    @Test
    fun `a daily handoff keeps the local time across a daylight saving change`() {
        val zone = ZoneId.of("Europe/Berlin")
        val start = LocalDateTime.parse("2026-03-27T09:00").atZone(zone).toInstant()
        val s = schedule(ShiftUnit.DAYS, zone = "Europe/Berlin", start = start)
        val shifts = Rotation.shifts(s, start, start.plus(Duration.ofDays(4)))
        shifts.forEach { assertEquals(9, it.startsAt.atZone(zone).hour, "handoff at ${it.startsAt}") }
        assertEquals(Duration.ofHours(23), Duration.between(shifts[1].startsAt, shifts[2].startsAt))
    }

    @Test
    fun `a window inside one shift returns that shift cut to the window`() {
        val s = schedule(ShiftUnit.WEEKS, 2)
        val from = t0.plus(Duration.ofDays(15))
        val shifts = Rotation.shifts(s, from, from.plus(Duration.ofHours(1)))
        assertEquals(1, shifts.size)
        assertEquals("b", shifts[0].userId)
        assertEquals(from, shifts[0].startsAt)
    }

    @Test
    fun `a later override wins over an earlier one and both cut the rotation`() {
        val s = schedule(ShiftUnit.WEEKS)
        val base = Rotation.shifts(s, t0, t0.plus(Duration.ofDays(7)))
        val o1 = mayday.oncall.domain.model.ScheduleOverride("o1", "s", "t", "x", t0.plus(Duration.ofDays(1)), t0.plus(Duration.ofDays(4)), createdBy = "u", createdAt = t0)
        val o2 = o1.copy(id = "o2", userId = "y", startsAt = t0.plus(Duration.ofDays(2)), endsAt = t0.plus(Duration.ofDays(3)), createdAt = t0.plusSeconds(1))
        val out = Rotation.apply(base, listOf(o2, o1))
        assertEquals(listOf("a", "x", "y", "x", "a"), out.map { it.userId })
        assertEquals(listOf(null, "o1", "o2", "o1", null), out.map { it.overrideId })
        assertEquals(t0, out.first().startsAt)
        assertEquals(t0.plus(Duration.ofDays(7)), out.last().endsAt)
    }

    @Test
    fun `an override longer than the window is cut to the window`() {
        val s = schedule(ShiftUnit.DAYS)
        val base = Rotation.shifts(s, t0, t0.plus(Duration.ofDays(1)))
        val o = mayday.oncall.domain.model.ScheduleOverride("o", "s", "t", "x", t0.minus(Duration.ofDays(3)), t0.plus(Duration.ofDays(3)), createdBy = "u", createdAt = t0)
        val out = Rotation.apply(base, listOf(o))
        assertEquals(1, out.size)
        assertEquals(t0, out[0].startsAt)
        assertEquals(t0.plus(Duration.ofDays(1)), out[0].endsAt)
    }
}
