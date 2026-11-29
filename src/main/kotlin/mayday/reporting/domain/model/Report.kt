package mayday.reporting.domain.model

import mayday.shared.domain.model.Severity

data class Report(
    val query: ReportQuery,
    val incidents: Int,
    val open: Int,
    val resolved: Int,
    val alerts: Int,
    val alertsWithIncident: Int,
    val bySeverity: Map<Severity, Int>,
    val mttaMinutes: Double?,
    val mttrMinutes: Double?,
    val mttdMinutes: Double?,
    val postmortemsRequired: Int,
    val postmortemsPublished: Int,
    val postmortemsOverdue: Int,
    val byTeam: List<TeamStats>,
    val byDay: List<DayStats>,
    val longest: List<IncidentDuration>,
)
