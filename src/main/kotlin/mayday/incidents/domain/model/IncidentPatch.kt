package mayday.incidents.domain.model

import java.time.Instant
import mayday.shared.domain.model.Severity

data class IncidentPatch(
    val title: String? = null,
    val description: String? = null,
    val severity: Severity? = null,
    val status: IncidentStatus? = null,
    val teamIds: List<String>? = null,
    val commanderId: String? = null,
    val impactStartedAt: Instant? = null,
    val impactEndedAt: Instant? = null,
    val discoveredAt: Instant? = null,
    val labels: Map<String, String>? = null,
    val postmortemRequired: Boolean? = null,
    val version: Long? = null,
)
