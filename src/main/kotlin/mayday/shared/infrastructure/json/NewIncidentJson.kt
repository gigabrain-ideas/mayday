package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.NewIncident
import mayday.shared.domain.model.Severity

@Serializable
data class NewIncidentJson(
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

fun NewIncident.toJson() =
    NewIncidentJson(
        title = title,
        description = description,
        severity = severity,
        teamIds = teamIds,
        commanderId = commanderId,
        impactStartedAt = impactStartedAt,
        discoveredAt = discoveredAt,
        labels = labels,
        alertIds = alertIds,
    )

fun NewIncidentJson.toDomain() =
    NewIncident(
        title = title,
        description = description,
        severity = severity,
        teamIds = teamIds,
        commanderId = commanderId,
        impactStartedAt = impactStartedAt,
        discoveredAt = discoveredAt,
        labels = labels,
        alertIds = alertIds,
    )
