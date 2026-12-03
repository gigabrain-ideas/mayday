package mayday.reporting.domain.services

import mayday.alerting.domain.model.AlertFilter
import mayday.directory.domain.primary.Directory
import mayday.identity.domain.model.Principal
import mayday.identity.domain.services.Access
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.PostmortemStatus
import mayday.reporting.domain.model.DayStats
import mayday.reporting.domain.model.IncidentDuration
import mayday.reporting.domain.model.Report
import mayday.reporting.domain.model.ReportQuery
import mayday.reporting.domain.model.TeamStats
import mayday.reporting.domain.primary.Reports
import mayday.reporting.domain.secondary.ReportSource
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.PriorityQueue

@Service
class ReportService(
    private val source: ReportSource,
    private val clock: Clock,
    private val directory: Directory,
) : Reports {
    override suspend fun report(by: Principal, q: ReportQuery): Report {
        val now = clock.instant()
        Access.requireRead(by)
        if (!q.to.isAfter(q.from)) throw Invalid("The end of the period must be after the start")
        if (Duration.between(q.from, q.to).toDays() > 731) throw Invalid("The period can be at most two years")
        val teamIds = q.teamIds.map { directory.team(it).id }.toSet()
        val teams = directory.teams().associateBy { it.id }
        val sevs = q.severities.toSet()

        var count = 0; var open = 0; var resolved = 0
        val bySeverity = Severity.entries.associateWith { 0 }.toMutableMap()
        val mtta = Mean(); val mttr = Mean(); val mttd = Mean()
        var pmRequired = 0; var pmPublished = 0; var pmOverdue = 0
        val teamCount = HashMap<String, Int>(); val teamOpen = HashMap<String, Int>(); val teamMttr = HashMap<String, Mean>()
        val teamAlerts = HashMap<String, Int>()
        val days = sortedMapOf<LocalDate, MutableMap<Severity, Int>>()
        val dayAlerts = HashMap<LocalDate, Int>()
        val longest = PriorityQueue<IncidentDuration>(compareBy { it.durationMinutes ?: 0.0 })

        var day = q.from.truncatedTo(ChronoUnit.DAYS)
        while (day.isBefore(q.to)) {
            days[day.atOffset(ZoneOffset.UTC).toLocalDate()] = Severity.entries.associateWith { 0 }.toMutableMap()
            day = day.plus(1, ChronoUnit.DAYS)
        }

        source.incidents(IncidentFilter(severities = sevs, teamIds = teamIds, from = q.from, to = q.to)) { inc ->
            count++
            if (inc.isOpen) open++ else resolved++
            bySeverity.merge(inc.severity, 1, Int::plus)
            inc.acknowledgedAt?.let { mtta.add(minutes(inc.reportedAt, it)) }
            val start = inc.impactStartedAt ?: inc.reportedAt
            val duration = inc.resolvedAt?.let { minutes(start, it) }
            duration?.let { mttr.add(it) }
            if (inc.impactStartedAt != null && inc.discoveredAt != null) mttd.add(minutes(inc.impactStartedAt, inc.discoveredAt))
            if (inc.postmortemRequired) {
                pmRequired++
                if (inc.postmortem?.status == PostmortemStatus.PUBLISHED) pmPublished++
                else if (inc.postmortemDueAt?.isBefore(now) == true) pmOverdue++
            }
            for (t in inc.teamIds) {
                if (teamIds.isNotEmpty() && t !in teamIds) continue
                teamCount.merge(t, 1, Int::plus)
                if (inc.isOpen) teamOpen.merge(t, 1, Int::plus)
                duration?.let { teamMttr.getOrPut(t) { Mean() }.add(it) }
            }
            days[inc.reportedAt.atOffset(ZoneOffset.UTC).toLocalDate()]?.merge(inc.severity, 1, Int::plus)
            longest.add(IncidentDuration(inc.key, inc.title, inc.severity, inc.status, duration ?: minutes(start, now), inc.teamIds))
            if (longest.size > 10) longest.poll()
        }

        var alertCount = 0; var alertsLinked = 0
        for (c in source.alertCounts(AlertFilter(severities = sevs, teamIds = teamIds, from = q.from, to = q.to))) {
            alertCount += c.alerts
            alertsLinked += c.withIncident
            teamAlerts.merge(c.teamId, c.alerts, Int::plus)
            dayAlerts.merge(c.day, c.alerts, Int::plus)
        }

        val teamStats = (teamCount.keys + teamAlerts.keys + teamIds).distinct().map { t ->
            TeamStats(t, teams[t]?.name ?: t, teamCount[t] ?: 0, teamOpen[t] ?: 0, teamMttr[t]?.value(), teamAlerts[t] ?: 0)
        }.sortedByDescending { it.incidents }

        return Report(
            query = q.copy(teamIds = teamIds.toList()),
            incidents = count,
            open = open,
            resolved = resolved,
            alerts = alertCount,
            alertsWithIncident = alertsLinked,
            bySeverity = bySeverity,
            mttaMinutes = mtta.value(),
            mttrMinutes = mttr.value(),
            mttdMinutes = mttd.value(),
            postmortemsRequired = pmRequired,
            postmortemsPublished = pmPublished,
            postmortemsOverdue = pmOverdue,
            byTeam = teamStats,
            byDay = days.map { (d, m) -> DayStats(d, m, dayAlerts[d] ?: 0) },
            longest = longest.sortedByDescending { it.durationMinutes ?: 0.0 },
        )
    }

    private fun minutes(a: Instant, b: Instant) = Duration.between(a, b).toSeconds() / 60.0

    private class Mean {
        private var sum = 0.0; private var n = 0
        fun add(v: Double) { if (v >= 0) { sum += v; n++ } }
        fun value(): Double? = if (n == 0) null else Math.round(sum / n * 10) / 10.0
    }
}
