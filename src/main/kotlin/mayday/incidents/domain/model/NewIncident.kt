package mayday.incidents.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Ts

@Serializable
data class NewIncident(
    val title: String,
    val description: String = "",
    val severity: Severity,
    val teamIds: List<String>,
    val commanderId: String? = null,
    val impactStartedAt: Ts? = null,
    val discoveredAt: Ts? = null,
    val labels: Map<String, String> = emptyMap(),
    val alertIds: List<String> = emptyList(),
)
