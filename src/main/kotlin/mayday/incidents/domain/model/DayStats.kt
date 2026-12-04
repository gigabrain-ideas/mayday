package mayday.incidents.domain.model

import mayday.shared.domain.model.Severity
import java.time.LocalDate

/** Incidents by severity and alerts of one UTC day. */
data class DayStats(
    val day: LocalDate,
    val bySeverity: Map<Severity, Int>,
    val alerts: Int,
)
