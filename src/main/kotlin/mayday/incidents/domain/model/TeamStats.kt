package mayday.incidents.domain.model

/** Incidents and alerts of one team in the period. */
data class TeamStats(
    val teamId: String,
    val teamName: String,
    val incidents: Int,
    val open: Int,
    val mttrMinutes: Double?,
    val alerts: Int,
)
