package mayday.oncall.domain.services

import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.SchedulePeriod
import mayday.oncall.domain.model.ScheduleRotation
import mayday.shared.domain.model.Invalid
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.TreeSet
import java.util.UUID

/** Pure resolution of rotations and overrides into schedule periods. No storage, no clock. */
object SchedulePeriods {
    private val MAX_WINDOW: Duration = Duration.ofDays(93)

    fun window(
        from: Instant,
        to: Instant,
    ) {
        if (!from.isBefore(to)) throw Invalid("'to' must be after 'from'")
        if (Duration.between(from, to) > MAX_WINDOW) throw Invalid("The time window can be at most 93 days")
    }

    fun zone(id: String): ZoneId =
        try {
            ZoneId.of(id)
        } catch (e: DateTimeException) {
            throw Invalid("Unknown time zone '$id'")
        }

    /** The length of one period of [r], for the look-ahead of "on call until". */
    fun length(r: ScheduleRotation): Duration =
        when (r.periodUnit) {
            PeriodUnit.HOURS -> Duration.ofHours(r.periodLength.toLong())
            PeriodUnit.DAYS -> Duration.ofDays(r.periodLength.toLong())
            PeriodUnit.WEEKS -> Duration.ofDays(7L * r.periodLength)
        }

    private fun boundary(
        r: ScheduleRotation,
        anchor: ZonedDateTime,
        k: Long,
    ): Instant =
        when (r.periodUnit) {
            PeriodUnit.HOURS -> anchor.toInstant().plus(Duration.ofHours(k * r.periodLength))
            PeriodUnit.DAYS -> anchor.plusDays(k * r.periodLength).toInstant()
            PeriodUnit.WEEKS -> anchor.plusWeeks(k * r.periodLength).toInstant()
        }

    /** Index of the period of [r] that contains [t]. Negative before the rotation starts. */
    fun index(
        r: ScheduleRotation,
        zone: ZoneId,
        t: Instant,
    ): Long {
        val anchor = r.startsAt.atZone(zone)
        val unitHours =
            when (r.periodUnit) {
                PeriodUnit.HOURS -> 1L
                PeriodUnit.DAYS -> 24L
                PeriodUnit.WEEKS -> 168L
            }
        var k = Math.floorDiv(ChronoUnit.HOURS.between(r.startsAt, t), unitHours * r.periodLength)
        while (boundary(r, anchor, k + 1) <= t) k++
        while (boundary(r, anchor, k) > t) k--
        return k
    }

    /** The times in [from, to) when [r] is on call: its daily windows, or all of it. Sorted and disjoint. */
    fun active(
        r: ScheduleRotation,
        zone: ZoneId,
        from: Instant,
        to: Instant,
    ): List<Pair<Instant, Instant>> {
        if (r.windows.isEmpty()) return listOf(from to to)
        val out = ArrayList<Pair<Instant, Instant>>()
        var day = from.atZone(zone).toLocalDate().minusDays(1)
        val last = to.atZone(zone).toLocalDate()
        while (!day.isAfter(last)) {
            for (w in r.windows) {
                val start = day.atTime(w.start).atZone(zone).toInstant()
                val end = (if (w.end <= w.start) day.plusDays(1) else day).atTime(w.end).atZone(zone).toInstant()
                val a = maxOf(start, from)
                val b = minOf(end, to)
                if (a < b) out += a to b
            }
            day = day.plusDays(1)
        }
        out.sortBy { it.first }
        val merged = ArrayList<Pair<Instant, Instant>>(out.size)
        for (p in out) {
            val prev = merged.lastOrNull()
            if (prev != null &&
                p.first <= prev.second
            ) {
                merged[merged.size - 1] = prev.first to maxOf(prev.second, p.second)
            } else {
                merged += p
            }
        }
        return merged
    }

    /** The periods of rotation [i] in [from, to), cut to its windows. Before the rotation starts nobody of it is on call. */
    fun rotation(
        s: Schedule,
        i: Int,
        from: Instant,
        to: Instant,
    ): List<SchedulePeriod> {
        val r = s.rotations[i]
        if (r.participants.isEmpty()) return emptyList()
        val start = maxOf(from, r.startsAt)
        if (start >= to) return emptyList()
        val zone = zone(s.timeZone)
        val active = active(r, zone, start, to)
        if (active.isEmpty()) return emptyList()
        val anchor = r.startsAt.atZone(zone)
        val out = ArrayList<SchedulePeriod>()
        var k = index(r, zone, start)
        var w = 0
        while (w < active.size) {
            val ps = maxOf(boundary(r, anchor, k), start)
            if (ps >= to) break
            val pe = minOf(boundary(r, anchor, k + 1), to)
            val user = r.participants[Math.floorMod(k, r.participants.size)]
            while (w < active.size && active[w].second <= ps) w++
            var j = w
            while (j < active.size && active[j].first < pe) {
                val a = maxOf(ps, active[j].first)
                val b = minOf(pe, active[j].second)
                if (a < b) out += SchedulePeriod(s.id, user, a, b, rotation = i)
                j++
            }
            k++
        }
        return out
    }

    /** Rotations in order (a later one wins where it is on call), then overrides in creation order. Adjacent equal periods are merged. */
    fun resolve(
        s: Schedule,
        overrides: List<ScheduleOverride>,
        from: Instant,
        to: Instant,
    ): List<SchedulePeriod> {
        if (!from.isBefore(to)) return emptyList()
        var periods = listOf(SchedulePeriod(s.id, null, from, to))
        for (i in s.rotations.indices) periods = overlay(periods, rotation(s, i, from, to))
        for (o in overrides.sortedBy { it.createdAt }) {
            val a = maxOf(o.startsAt, from)
            val b = minOf(o.endsAt, to)
            if (a < b) periods = overlay(periods, listOf(SchedulePeriod(s.id, o.userId, a, b, o.id)))
        }
        return periods
    }

    /** [top] replaces [base] where it has periods. Both are sorted and disjoint; [base] covers the window. */
    private fun overlay(
        base: List<SchedulePeriod>,
        top: List<SchedulePeriod>,
    ): List<SchedulePeriod> {
        if (top.isEmpty()) return base
        val points = TreeSet<Instant>()
        base.forEach {
            points += it.startsAt
            points += it.endsAt
        }
        top.forEach {
            points += it.startsAt
            points += it.endsAt
        }
        val ps = points.toList()
        val out = ArrayList<SchedulePeriod>(base.size + top.size)
        var bi = 0
        var ti = 0
        for (n in 0 until ps.size - 1) {
            val a = ps[n]
            val b = ps[n + 1]
            while (bi < base.size && base[bi].endsAt <= a) bi++
            while (ti < top.size && top[ti].endsAt <= a) ti++
            val src = top.getOrNull(ti)?.takeIf { it.startsAt <= a } ?: base.getOrNull(bi)?.takeIf { it.startsAt <= a } ?: continue
            val last = out.lastOrNull()
            if (last != null && last.endsAt == a && last.userId == src.userId && last.overrideId == src.overrideId &&
                last.rotation == src.rotation
            ) {
                out[out.size - 1] = last.copy(endsAt = b)
            } else {
                out += src.copy(startsAt = a, endsAt = b)
            }
        }
        return out
    }
}
