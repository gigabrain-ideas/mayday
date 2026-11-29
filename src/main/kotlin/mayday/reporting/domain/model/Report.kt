package mayday.reporting.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class Report(
    val query: ReportQuery,
    val incidents: Int,
    val open: Int,
    val resolved: Int,
    val alerts: Int,
    val alertsWithIncident: Int,
    val bySeverity: Map<String, Int>,
    val mttaMinutes: Double?,
    val mttrMinutes: Double?,
    val mttdMinutes: Double?,
    val postmortemsRequired: Int,
    val postmortemsPublished: Int,
    val postmortemsOverdue: Int,
    val byTeam: List<TeamRow>,
    val byDay: List<DayRow>,
    val longest: List<IncidentRow>,
)
