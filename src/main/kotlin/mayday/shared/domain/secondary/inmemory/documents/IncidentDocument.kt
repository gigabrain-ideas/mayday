package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentStatus
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class IncidentDocument(
    val id: Id,
    val number: Long,
    val key: String,
    val title: String,
    val description: String = "",
    val severity: Severity,
    val status: IncidentStatus = IncidentStatus.INVESTIGATING,
    val teamIds: List<Id>,
    val commanderId: Id? = null,
    val impactStartedAt: Ts? = null,
    val impactEndedAt: Ts? = null,
    val discoveredAt: Ts? = null,
    val reportedAt: Ts,
    val acknowledgedAt: Ts? = null,
    val resolvedAt: Ts? = null,
    val postmortemRequired: Boolean = false,
    val postmortemDueAt: Ts? = null,
    val postmortem: PostmortemDocument? = null,
    val resolutionNotes: String = "",
    val alertIds: List<Id> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val createdBy: ActorDocument,
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)

fun Incident.toDocument() =
    IncidentDocument(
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
        postmortem = postmortem?.toDocument(),
        resolutionNotes = resolutionNotes,
        alertIds = alertIds,
        labels = labels,
        createdBy = createdBy.toDocument(),
        createdAt = createdAt,
        updatedAt = updatedAt,
        version = version,
    )

fun IncidentDocument.toDomain() =
    Incident(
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
        postmortem = postmortem?.toDomain(),
        resolutionNotes = resolutionNotes,
        alertIds = alertIds,
        labels = labels,
        createdBy = createdBy.toDomain(),
        createdAt = createdAt,
        updatedAt = updatedAt,
        version = version,
    )
