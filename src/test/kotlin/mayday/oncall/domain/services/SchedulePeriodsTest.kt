package mayday.oncall.domain.services

import mayday.oncall.domain.model.DailyWindow
import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.ScheduleRotation
import mayday.shared.domain.model.Ids
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SchedulePeriodsTest {
    private val t0 = Instant.parse("2026-01-05T09:00:00Z")
    private val idA = Ids.new()
    private val idB = Ids.new()
    private val idC = Ids.new()
    private val idN = Ids.new()
    private val idO = Ids.new()
    private val idO1 = Ids.new()
    private val idO2 = Ids.new()
    private val idS = Ids.new()
    private val idT = Ids.new()
    private val idU = Ids.new()
    private val idX = Ids.new()
    private val idY = Ids.new()

    private fun rotation(
        unit: PeriodUnit,
        length: Int = 1,
        start: Instant = t0,
        people: List<UUID> = listOf(idA, idB, idC),
        windows: List<DailyWindow> = emptyList(),
    ) = ScheduleRotation("r", start, length, unit, people, windows)

    private fun schedule(
        vararg rotations: ScheduleRotation,
        zone: String = "UTC",
    ) = Schedule(idS, listOf(idT), "Primary", zone, rotations.toList(), createdAt = t0, updatedAt = t0)

    private fun window(
        from: String,
        to: String,
    ) = DailyWindow(LocalTime.parse(from), LocalTime.parse(to))

    private fun resolve(
        s: Schedule,
        from: Instant,
        to: Instant,
        overrides: List<ScheduleOverride> = emptyList(),
    ) = SchedulePeriods.resolve(s, overrides, from, to)

    @Test
    fun `a weekly rotation hands off every week in participant order and wraps`() {
        val periods = resolve(schedule(rotation(PeriodUnit.WEEKS)), t0, t0.plus(Duration.ofDays(28)))
        assertEquals(listOf(idA, idB, idC, idA), periods.map { it.userId })
        assertEquals(t0.plus(Duration.ofDays(7)), periods[0].endsAt)
        assertEquals(listOf(0, 0, 0, 0), periods.map { it.rotation })
    }

    @Test
    fun `nobody is on call before the rotation starts`() {
        val periods = resolve(schedule(rotation(PeriodUnit.DAYS)), t0.minus(Duration.ofHours(5)), t0.plus(Duration.ofHours(1)))
        assertNull(periods.first().userId)
        assertEquals(t0, periods.first().endsAt)
        assertEquals(idA, periods.last().userId)
    }

    @Test
    fun `a daily handoff keeps the local time across a daylight saving change`() {
        val zone = ZoneId.of("Europe/Berlin")
        val start = LocalDateTime.parse("2026-03-27T09:00").atZone(zone).toInstant()
        val periods =
            resolve(schedule(rotation(PeriodUnit.DAYS, start = start), zone = "Europe/Berlin"), start, start.plus(Duration.ofDays(4)))
        periods.forEach { assertEquals(9, it.startsAt.atZone(zone).hour, "handoff at ${it.startsAt}") }
        assertEquals(Duration.ofHours(23), Duration.between(periods[1].startsAt, periods[2].startsAt))
    }

    @Test
    fun `periods of any length in hours hand off on time`() {
        val periods = resolve(schedule(rotation(PeriodUnit.HOURS, 8)), t0, t0.plus(Duration.ofDays(1)))
        assertEquals(listOf(idA, idB, idC), periods.map { it.userId })
        assertEquals(t0.plus(Duration.ofHours(16)), periods[2].startsAt)
    }

    @Test
    fun `a time span inside one period returns that period cut to the span`() {
        val from = t0.plus(Duration.ofDays(15))
        val periods = resolve(schedule(rotation(PeriodUnit.WEEKS, 2)), from, from.plus(Duration.ofHours(1)))
        assertEquals(1, periods.size)
        assertEquals(idB, periods[0].userId)
        assertEquals(from, periods[0].startsAt)
    }

    @Test
    fun `daily windows put the rotation on call only inside the windows`() {
        val day = Instant.parse("2026-01-05T00:00:00Z")
        val r = rotation(PeriodUnit.WEEKS, start = day, windows = listOf(window("09:00", "12:00"), window("13:00", "17:00")))
        val periods = resolve(schedule(r), day, day.plus(Duration.ofDays(1)))
        assertEquals(listOf(null, idA, null, idA, null), periods.map { it.userId })
        assertEquals(day.plus(Duration.ofHours(13)), periods[3].startsAt)
        assertEquals(day.plus(Duration.ofHours(17)), periods[3].endsAt)
    }

    @Test
    fun `a window that ends at or before its start ends on the next day`() {
        val day = Instant.parse("2026-01-05T00:00:00Z")
        val r = rotation(PeriodUnit.DAYS, start = day, windows = listOf(window("22:00", "06:00")))
        val periods = resolve(schedule(r), day.plus(Duration.ofHours(12)), day.plus(Duration.ofHours(36)))
        assertEquals(listOf(null, idA, idB, null), periods.map { it.userId })
        assertEquals(day.plus(Duration.ofHours(22)), periods[1].startsAt)
        assertEquals(day.plus(Duration.ofHours(30)), periods[2].endsAt)
    }

    @Test
    fun `a later rotation wins where its windows overlap an earlier rotation`() {
        val day = Instant.parse("2026-01-05T00:00:00Z")
        val base = rotation(PeriodUnit.WEEKS, start = day, people = listOf(idA))
        val nights = rotation(PeriodUnit.WEEKS, start = day, people = listOf(idN), windows = listOf(window("18:00", "08:00")))
        val periods = resolve(schedule(base, nights), day.plus(Duration.ofHours(12)), day.plus(Duration.ofHours(36)))
        assertEquals(listOf(idA, idN, idA), periods.map { it.userId })
        assertEquals(listOf(0, 1, 0), periods.map { it.rotation })
        assertEquals(day.plus(Duration.ofHours(32)), periods[2].startsAt)
    }

    @Test
    fun `a later override wins over an earlier one and both cut the rotation`() {
        val o1 =
            ScheduleOverride(
                idO1,
                idS,
                listOf(idT),
                idX,
                t0.plus(Duration.ofDays(1)),
                t0.plus(Duration.ofDays(4)),
                createdBy = idU,
                createdAt = t0,
            )
        val o2 =
            o1.copy(
                id = idO2,
                userId = idY,
                startsAt = t0.plus(Duration.ofDays(2)),
                endsAt = t0.plus(Duration.ofDays(3)),
                createdAt = t0.plusSeconds(1),
            )
        val out = resolve(schedule(rotation(PeriodUnit.WEEKS)), t0, t0.plus(Duration.ofDays(7)), listOf(o2, o1))
        assertEquals(listOf(idA, idX, idY, idX, idA), out.map { it.userId })
        assertEquals(listOf(null, idO1, idO2, idO1, null), out.map { it.overrideId })
        assertEquals(t0, out.first().startsAt)
        assertEquals(t0.plus(Duration.ofDays(7)), out.last().endsAt)
    }

    @Test
    fun `an override longer than the time span is cut to the span`() {
        val o =
            ScheduleOverride(
                idO,
                idS,
                listOf(idT),
                idX,
                t0.minus(Duration.ofDays(3)),
                t0.plus(Duration.ofDays(3)),
                createdBy = idU,
                createdAt = t0,
            )
        val out = resolve(schedule(rotation(PeriodUnit.DAYS)), t0, t0.plus(Duration.ofDays(1)), listOf(o))
        assertEquals(1, out.size)
        assertEquals(t0, out[0].startsAt)
        assertEquals(t0.plus(Duration.ofDays(1)), out[0].endsAt)
    }

    @Test
    fun `an override fills a gap between windows`() {
        val day = Instant.parse("2026-01-05T00:00:00Z")
        val r = rotation(PeriodUnit.WEEKS, start = day, windows = listOf(window("09:00", "17:00")))
        val o =
            ScheduleOverride(
                idO,
                idS,
                listOf(idT),
                idX,
                day.plus(Duration.ofHours(17)),
                day.plus(Duration.ofHours(20)),
                createdBy = idU,
                createdAt = t0,
            )
        val out = resolve(schedule(r), day, day.plus(Duration.ofDays(1)), listOf(o))
        assertEquals(listOf(null, idA, idX, null), out.map { it.userId })
    }

    @Test
    fun `the person on the night shift is on call after midnight`() {
        val day = Instant.parse("2026-01-06T00:00:00Z")
        val r = rotation(PeriodUnit.WEEKS, start = day.minus(Duration.ofDays(1)), windows = listOf(window("22:00", "06:00")))
        val out = resolve(schedule(r), day.plus(Duration.ofHours(2)), day.plus(Duration.ofHours(3)))
        assertEquals(listOf(idA), out.map { it.userId })
    }

    @Test
    fun `after the clocks go back the handoff stays at nine in the morning local time`() {
        val zone = ZoneId.of("Europe/Berlin")
        val start = LocalDateTime.parse("2026-10-22T09:00").atZone(zone).toInstant()
        val beforeHandoff = LocalDateTime.parse("2026-10-26T08:30").atZone(zone).toInstant()
        val out =
            resolve(
                schedule(rotation(PeriodUnit.DAYS, start = start), zone = "Europe/Berlin"),
                beforeHandoff,
                beforeHandoff.plus(Duration.ofMinutes(10)),
            )
        assertEquals(listOf(idA), out.map { it.userId })
    }
}
