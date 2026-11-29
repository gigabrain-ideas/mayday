package mayday.reporting.domain.model

/** Alerts of one team on one UTC day of firstSeenAt, and how many of them have an incident. */
data class AlertCount(val teamId: String, val day: java.time.LocalDate, val alerts: Int, val withIncident: Int)
