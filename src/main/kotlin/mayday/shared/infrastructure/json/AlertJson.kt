package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertStatus
import mayday.shared.domain.model.Severity

@Serializable
data class AlertJson(
    val id: String,
    val fingerprint: String,
    val source: String,
    val title: String,
    val description: String = "",
    val severity: Severity,
    val status: AlertStatus = AlertStatus.FIRING,
    val teamIds: List<String> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
    val runbookUrl: String? = null,
    val incidentId: String? = null,
    val firstSeenAt: Ts,
    val lastSeenAt: Ts,
    val count: Long = 1,
    val acknowledgedBy: ActorJson? = null,
    val resolvedAt: Ts? = null,
    val resolvedBy: ActorJson? = null,
    val resolvedUnderRunbook: String? = null,
    val version: Long = 1,
)

fun Alert.toJson() =
    AlertJson(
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
        count = count,
        acknowledgedBy = acknowledgedBy?.toJson(),
        resolvedAt = resolvedAt,
        resolvedBy = resolvedBy?.toJson(),
        resolvedUnderRunbook = resolvedUnderRunbook,
        version = version,
    )
