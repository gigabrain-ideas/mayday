package mayday.incidents.domain.model

import java.time.LocalDate
import java.util.UUID

/** Alerts of one team on one UTC day of firstSeenAt, and how many of them have an incident. */
data class AlertCount(
    val teamId: UUID,
    val day: LocalDate,
    val alerts: Int,
    val withIncident: Int,
)
