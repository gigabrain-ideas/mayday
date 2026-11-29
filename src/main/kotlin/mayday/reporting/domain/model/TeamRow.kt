package mayday.reporting.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class TeamRow(val teamId: String, val teamName: String, val incidents: Int, val open: Int, val mttrMinutes: Double?, val alerts: Int)
