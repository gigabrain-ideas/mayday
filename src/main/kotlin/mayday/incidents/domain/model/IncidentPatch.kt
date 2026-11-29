package mayday.incidents.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Ts

@Serializable
data class IncidentPatch(
    val title: String? = null,
    val description: String? = null,
    val severity: Severity? = null,
    val status: IncidentStatus? = null,
    val teamIds: List<String>? = null,
    val commanderId: String? = null,
    val impactStartedAt: Ts? = null,
    val impactEndedAt: Ts? = null,
    val discoveredAt: Ts? = null,
    val labels: Map<String, String>? = null,
    val postmortemRequired: Boolean? = null,
    val version: Long? = null,
)
