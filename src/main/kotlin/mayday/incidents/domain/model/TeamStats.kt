package mayday.incidents.domain.model

import java.util.UUID

/** Incidents and alerts of one team in the period. */
data class TeamStats(
    val teamId: UUID,
    val teamName: String,
    val incidents: Int,
    val open: Int,
    val mttrMinutes: Double?,
    val alerts: Int,
)
