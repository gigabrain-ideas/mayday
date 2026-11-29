package mayday.reporting.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class DayRow(val day: String, val bySeverity: Map<String, Int>, val alerts: Int)
