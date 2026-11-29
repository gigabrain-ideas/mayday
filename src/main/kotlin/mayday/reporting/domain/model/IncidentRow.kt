package mayday.reporting.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Severity

@Serializable
data class IncidentRow(val key: String, val title: String, val severity: Severity, val status: String, val durationMinutes: Double?, val teamIds: List<String>)
