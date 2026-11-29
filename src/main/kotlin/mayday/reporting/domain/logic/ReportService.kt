package mayday.reporting.domain.logic

import org.springframework.stereotype.Service
import mayday.alerting.domain.model.AlertFilter
import mayday.directory.ports.primary.Directory
import mayday.identity.domain.logic.Access
import mayday.identity.domain.model.Principal
import mayday.incidents.domain.model.IncidentFilter
import mayday.reporting.ports.secondary.ReportSource
import mayday.incidents.domain.model.PostmortemStatus
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import mayday.reporting.domain.model.DayRow
import mayday.reporting.domain.model.IncidentRow
import mayday.reporting.domain.model.Report
import mayday.reporting.domain.model.ReportQuery
import mayday.reporting.domain.model.TeamRow
import mayday.reporting.ports.primary.Reports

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
        val bySeverity = Severity.entries.associate { it.name to 0 }.toMutableMap()
        val mtta = Mean(); val mttr = Mean(); val mttd = Mean()
        var pmRequired = 0; var pmPublished = 0; var pmOverdue = 0
        val teamCount = HashMap<String, Int>(); val teamOpen = HashMap<String, Int>(); val teamMttr = HashMap<String, Mean>()
        val teamAlerts = HashMap<String, Int>()
        val days = sortedMapOf<String, MutableMap<String, Int>>()
        val dayAlerts = HashMap<String, Int>()
        val longest = java.util.PriorityQueue<IncidentRow>(compareBy { it.durationMinutes ?: 0.0 })

        var day = q.from.truncatedTo(ChronoUnit.DAYS)
        while (day.isBefore(q.to)) {
            days[day.atOffset(ZoneOffset.UTC).toLocalDate().toString()] = Severity.entries.associate { it.name to 0 }.toMutableMap()
            day = day.plus(1, ChronoUnit.DAYS)
        }

        source.incidents(IncidentFilter(severities = sevs, teamIds = teamIds, from = q.from, to = q.to)) { inc ->
            count++
            if (inc.isOpen) open++ else resolved++
            bySeverity.merge(inc.severity.name, 1, Int::plus)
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
            days[inc.reportedAt.atOffset(ZoneOffset.UTC).toLocalDate().toString()]?.merge(inc.severity.name, 1, Int::plus)
            longest.add(IncidentRow(inc.key, inc.title, inc.severity, inc.status.name, duration ?: minutes(start, now), inc.teamIds))
            if (longest.size > 10) longest.poll()
        }

        var alertCount = 0; var alertsLinked = 0
        for (c in source.alertCounts(AlertFilter(severities = sevs, teamIds = teamIds, from = q.from, to = q.to))) {
            alertCount += c.alerts
            alertsLinked += c.withIncident
            teamAlerts.merge(c.teamId, c.alerts, Int::plus)
            dayAlerts.merge(c.day.toString(), c.alerts, Int::plus)
        }

        val teamRows = (teamCount.keys + teamAlerts.keys + teamIds).distinct().map { t ->
            TeamRow(t, teams[t]?.name ?: t, teamCount[t] ?: 0, teamOpen[t] ?: 0, teamMttr[t]?.value(), teamAlerts[t] ?: 0)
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
            byTeam = teamRows,
            byDay = days.map { (d, m) -> DayRow(d, m, dayAlerts[d] ?: 0) },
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
