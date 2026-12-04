package mayday.oncall.domain.services

import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.Shift
import mayday.oncall.domain.model.ShiftUnit
import mayday.shared.domain.model.Invalid
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** Pure rotation math. No storage, no clock. */
object Rotation {
    private val MAX_WINDOW: Duration = Duration.ofDays(93)

    fun window(from: Instant, to: Instant) {
        if (!from.isBefore(to)) throw Invalid("'to' must be after 'from'")
        if (Duration.between(from, to) > MAX_WINDOW) throw Invalid("The time window can be at most 93 days")
    }

    fun zone(id: String): ZoneId = try { ZoneId.of(id) } catch (e: DateTimeException) { throw Invalid("Unknown time zone '$id'") }

    private fun boundary(s: Schedule, anchor: ZonedDateTime, k: Long): Instant = when (s.shiftUnit) {
        ShiftUnit.HOURS -> anchor.toInstant().plus(Duration.ofHours(k * s.shiftLength))
        ShiftUnit.DAYS -> anchor.plusDays(k * s.shiftLength).toInstant()
        ShiftUnit.WEEKS -> anchor.plusWeeks(k * s.shiftLength).toInstant()
    }

    /** Index of the shift that contains [t]. Negative before the rotation starts. */
    fun index(s: Schedule, t: Instant): Long {
        val anchor = s.rotationStart.atZone(zone(s.timeZone))
        val unitHours = when (s.shiftUnit) { ShiftUnit.HOURS -> 1L; ShiftUnit.DAYS -> 24L; ShiftUnit.WEEKS -> 168L }
        var k = Math.floorDiv(ChronoUnit.HOURS.between(s.rotationStart, t), unitHours * s.shiftLength)
        while (boundary(s, anchor, k + 1) <= t) k++
        while (boundary(s, anchor, k) > t) k--
        return k
    }

    /** Rotation shifts that overlap [from, to), cut to the window. Before [Schedule.rotationStart] nobody is on call. */
    fun shifts(s: Schedule, from: Instant, to: Instant): List<Shift> {
        if (!from.isBefore(to)) return emptyList()
        val out = ArrayList<Shift>()
        if (from < s.rotationStart) out += Shift(s.id, null, from, minOf(to, s.rotationStart))
        if (to <= s.rotationStart) return out
        val anchor = s.rotationStart.atZone(zone(s.timeZone))
        var k = index(s, maxOf(from, s.rotationStart))
        while (true) {
            val start = boundary(s, anchor, k)
            if (start >= to) break
            val end = boundary(s, anchor, k + 1)
            val user = s.participants.takeIf { it.isNotEmpty() }?.let { it[Math.floorMod(k, it.size).toInt()] }
            out += Shift(s.id, user, maxOf(start, from), minOf(end, to))
            k++
        }
        return out
    }

    /** Applies overrides in creation order: each one replaces what is below it in its period. Adjacent equal shifts are merged. */
    fun apply(base: List<Shift>, overrides: List<ScheduleOverride>): List<Shift> {
        var segs = base
        for (o in overrides.sortedBy { it.createdAt }) {
            val next = ArrayList<Shift>(segs.size + 2)
            var inserted = false
            for (s in segs) {
                if (s.endsAt <= o.startsAt || s.startsAt >= o.endsAt) { next += s; continue }
                if (s.startsAt < o.startsAt) next += s.copy(endsAt = o.startsAt)
                if (!inserted) { next += Shift(s.scheduleId, o.userId, maxOf(o.startsAt, s.startsAt), o.endsAt, o.id); inserted = true }
                if (s.endsAt > o.endsAt) next += s.copy(startsAt = o.endsAt)
            }
            val windowEnd = segs.lastOrNull()?.endsAt
            segs = next.map { if (it.overrideId == o.id && windowEnd != null && it.endsAt > windowEnd) it.copy(endsAt = windowEnd) else it }
        }
        return merge(segs)
    }

    private fun merge(segs: List<Shift>): List<Shift> {
        val out = ArrayList<Shift>(segs.size)
        for (s in segs) {
            val last = out.lastOrNull()
            if (last != null && last.userId == s.userId && last.overrideId == s.overrideId && last.endsAt == s.startsAt) out[out.size - 1] = last.copy(endsAt = s.endsAt)
            else out += s
        }
        return out
    }
}
