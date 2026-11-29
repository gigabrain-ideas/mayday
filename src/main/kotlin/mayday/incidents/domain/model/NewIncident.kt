package mayday.incidents.domain.model

import java.time.Instant
import mayday.shared.domain.model.Severity

data class NewIncident(
    val title: String,
    val description: String = "",
    val severity: Severity,
    val teamIds: List<String>,
    val commanderId: String? = null,
    val impactStartedAt: Instant? = null,
    val discoveredAt: Instant? = null,
    val labels: Map<String, String> = emptyMap(),
    val alertIds: List<String> = emptyList(),
)
