package mayday.incidents.domain.model

import java.time.LocalDate
import mayday.shared.domain.model.Severity

/** Incidents by severity and alerts of one UTC day. */
data class DayStats(val day: LocalDate, val bySeverity: Map<Severity, Int>, val alerts: Int)
