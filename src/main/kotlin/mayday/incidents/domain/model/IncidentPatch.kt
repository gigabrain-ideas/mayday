package mayday.incidents.domain.model

import mayday.shared.domain.model.Severity
import java.time.Instant
import java.util.UUID

data class IncidentPatch(
    val title: String? = null,
    val description: String? = null,
    val severity: Severity? = null,
    val status: IncidentStatus? = null,
    val teamIds: List<UUID>? = null,
    val commanderId: UUID? = null,
    val impactStartedAt: Instant? = null,
    val impactEndedAt: Instant? = null,
    val discoveredAt: Instant? = null,
    val labels: Map<String, String>? = null,
    val postmortemRequired: Boolean? = null,
    val version: Long? = null,
)
