package mayday.incidents.domain.model

import mayday.shared.domain.model.Severity
import java.time.Instant
import java.util.UUID

data class NewIncident(
    val title: String,
    val description: String = "",
    val severity: Severity,
    val teamIds: List<UUID>,
    val commanderId: UUID? = null,
    val impactStartedAt: Instant? = null,
    val discoveredAt: Instant? = null,
    val labels: Map<String, String> = emptyMap(),
    val alertIds: List<UUID> = emptyList(),
)
