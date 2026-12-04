package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.shared.domain.model.Severity

@Serializable
data class AlertSignalJson(
    val title: String,
    val severity: Severity = Severity.SEV3,
    val team: String = "",
    val source: String = "api",
    val fingerprint: String? = null,
    val status: AlertStatus = AlertStatus.FIRING,
    val description: String = "",
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
    val teams: List<String> = emptyList(),
    val runbookUrl: String? = null,
)

fun AlertSignal.toJson() =
    AlertSignalJson(
        title = title,
        severity = severity,
        team = team,
        source = source,
        fingerprint = fingerprint,
        status = status,
        description = description,
        labels = labels,
        externalUrl = externalUrl,
        teams = teams,
        runbookUrl = runbookUrl,
    )

fun AlertSignalJson.toDomain() =
    AlertSignal(
        title = title,
        severity = severity,
        team = team,
        source = source,
        fingerprint = fingerprint,
        status = status,
        description = description,
        labels = labels,
        externalUrl = externalUrl,
        teams = teams,
        runbookUrl = runbookUrl,
    )
