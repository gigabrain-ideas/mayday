package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.shared.domain.model.Severity

@Serializable
data class AlertSignalJson(
    val title: String,
    val severity: Severity = AlertSignal.DEFAULT_SEVERITY,
    /** The alert label of a team. */
    val team: String = "",
    val source: String = "",
    val fingerprint: String? = null,
    val status: AlertStatus = AlertStatus.FIRING,
    val description: String = "",
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
    /** More alert labels, added to [team]. */
    val teams: List<String> = emptyList(),
    val runbookUrl: String? = null,
)

fun AlertSignal.toJson() =
    AlertSignalJson(
        title = title,
        severity = severity,
        team = alertLabels.firstOrNull().orEmpty(),
        source = source,
        fingerprint = fingerprint,
        status = status,
        description = description,
        labels = labels,
        externalUrl = externalUrl,
        teams = alertLabels.drop(1),
        runbookUrl = runbookUrl,
    )

fun AlertSignalJson.toDomain() =
    AlertSignal(
        title = title,
        severity = severity,
        alertLabels = (listOf(team) + teams).map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        source = source,
        fingerprint = fingerprint,
        status = status,
        description = description,
        labels = labels,
        externalUrl = externalUrl,
        runbookUrl = runbookUrl,
    )
