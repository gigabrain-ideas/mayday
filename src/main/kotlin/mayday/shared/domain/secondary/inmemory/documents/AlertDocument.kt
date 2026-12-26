package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertStatus
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class AlertDocument(
    val id: Id,
    val fingerprint: String,
    val source: String,
    val title: String,
    val description: String = "",
    val severity: Severity,
    val status: AlertStatus = AlertStatus.FIRING,
    /** Journals before many teams per item hold only this. */
    val teamId: Id? = null,
    val teamIds: List<Id> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
    val runbookUrl: String? = null,
    val incidentId: Id? = null,
    val firstSeenAt: Ts,
    val lastSeenAt: Ts,
    val firingSince: Ts? = null,
    val count: Long = 1,
    val acknowledgedBy: ActorDocument? = null,
    val resolvedAt: Ts? = null,
    val resolvedBy: ActorDocument? = null,
    val resolvedUnderRunbook: Id? = null,
    val version: Long = 1,
)

fun Alert.toDocument() =
    AlertDocument(
        id = id,
        fingerprint = fingerprint,
        source = source,
        title = title,
        description = description,
        severity = severity,
        status = status,
        teamIds = teamIds,
        labels = labels,
        externalUrl = externalUrl,
        runbookUrl = runbookUrl,
        incidentId = incidentId,
        firstSeenAt = firstSeenAt,
        lastSeenAt = lastSeenAt,
        firingSince = firingSince,
        count = count,
        acknowledgedBy = acknowledgedBy?.toDocument(),
        resolvedAt = resolvedAt,
        resolvedBy = resolvedBy?.toDocument(),
        resolvedUnderRunbook = resolvedUnderRunbook,
        version = version,
    )

fun AlertDocument.toDomain() =
    Alert(
        id = id,
        fingerprint = fingerprint,
        source = source,
        title = title,
        description = description,
        severity = severity,
        status = status,
        teamIds =
            teamIds.ifEmpty {
                listOfNotNull(teamId)
            },
        labels = labels,
        externalUrl = externalUrl,
        runbookUrl = runbookUrl,
        incidentId = incidentId,
        firstSeenAt = firstSeenAt,
        lastSeenAt = lastSeenAt,
        firingSince = firingSince,
        count = count,
        acknowledgedBy = acknowledgedBy?.toDomain(),
        resolvedAt = resolvedAt,
        resolvedBy = resolvedBy?.toDomain(),
        resolvedUnderRunbook = resolvedUnderRunbook,
        version = version,
    )
