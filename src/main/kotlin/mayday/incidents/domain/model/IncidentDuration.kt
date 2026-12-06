package mayday.incidents.domain.model

import mayday.incidents.domain.model.IncidentStatus
import mayday.shared.domain.model.Severity
import java.util.UUID

/** How long one incident lasted, or lasts until now when it is open. */
data class IncidentDuration(
    val key: String,
    val title: String,
    val severity: Severity,
    val status: IncidentStatus,
    val durationMinutes: Double?,
    val teamIds: List<UUID>,
)
