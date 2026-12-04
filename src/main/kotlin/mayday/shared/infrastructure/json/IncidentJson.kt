package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentStatus
import mayday.shared.domain.model.Severity

@Serializable
data class IncidentJson(
    val id: String,
    val number: Long,
    val key: String,
    val title: String,
    val description: String = "",
    val severity: Severity,
    val status: IncidentStatus = IncidentStatus.INVESTIGATING,
    val teamIds: List<String>,
    val commanderId: String? = null,
    val impactStartedAt: Ts? = null,
    val impactEndedAt: Ts? = null,
    val discoveredAt: Ts? = null,
    val reportedAt: Ts,
    val acknowledgedAt: Ts? = null,
    val resolvedAt: Ts? = null,
    val postmortemRequired: Boolean = false,
    val postmortemDueAt: Ts? = null,
    val postmortem: PostmortemJson? = null,
    val resolutionNotes: String = "",
    val alertIds: List<String> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val createdBy: ActorJson,
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)

fun Incident.toJson() =
    IncidentJson(
        id = id,
        number = number,
        key = key,
        title = title,
        description = description,
        severity = severity,
        status = status,
        teamIds = teamIds,
        commanderId = commanderId,
        impactStartedAt = impactStartedAt,
        impactEndedAt = impactEndedAt,
        discoveredAt = discoveredAt,
        reportedAt = reportedAt,
        acknowledgedAt = acknowledgedAt,
        resolvedAt = resolvedAt,
        postmortemRequired = postmortemRequired,
        postmortemDueAt = postmortemDueAt,
        postmortem = postmortem?.toJson(),
        resolutionNotes = resolutionNotes,
        alertIds = alertIds,
        labels = labels,
        createdBy = createdBy.toJson(),
        createdAt = createdAt,
        updatedAt = updatedAt,
        version = version,
    )
