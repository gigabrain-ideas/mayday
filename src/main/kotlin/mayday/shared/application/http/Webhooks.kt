package mayday.shared.application.http

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.shared.domain.model.Severity
import java.time.Instant

/** The webhook body of Prometheus Alertmanager (version 4). */
@Serializable
data class AlertmanagerWebhook(
    val version: String = "",
    val groupKey: String = "",
    val status: String = "",
    val receiver: String = "",
    val groupLabels: Map<String, String> = emptyMap(),
    val commonLabels: Map<String, String> = emptyMap(),
    val commonAnnotations: Map<String, String> = emptyMap(),
    val externalURL: String = "",
    val alerts: List<AlertmanagerAlert> = emptyList(),
)

@Serializable
data class AlertmanagerAlert(
    val status: String = "firing",
    val labels: Map<String, String> = emptyMap(),
    val annotations: Map<String, String> = emptyMap(),
    val startsAt: String? = null,
    val endsAt: String? = null,
    val generatorURL: String? = null,
    val fingerprint: String? = null,
)

/** The webhook body of Grafana alerting: the Alertmanager body with Grafana fields. */
@Serializable
data class GrafanaWebhook(
    val receiver: String = "",
    val status: String = "",
    val orgId: Long = 0,
    val groupLabels: Map<String, String> = emptyMap(),
    val commonLabels: Map<String, String> = emptyMap(),
    val commonAnnotations: Map<String, String> = emptyMap(),
    val externalURL: String = "",
    val title: String = "",
    val state: String = "",
    val message: String = "",
    val alerts: List<GrafanaAlert> = emptyList(),
)

@Serializable
data class GrafanaAlert(
    val status: String = "firing",
    val labels: Map<String, String> = emptyMap(),
    val annotations: Map<String, String> = emptyMap(),
    val startsAt: String? = null,
    val endsAt: String? = null,
    val generatorURL: String? = null,
    val fingerprint: String? = null,
    val silenceURL: String? = null,
    val dashboardURL: String? = null,
    val panelURL: String? = null,
    val imageURL: String? = null,
    val values: Map<String, JsonElement>? = null,
    val valueString: String? = null,
)

/** One alert that the Loki or Mimir ruler posts to the Alertmanager API v2. An end time in the past resolves it. */
@Serializable
data class PostableAlert(
    val labels: Map<String, String> = emptyMap(),
    val annotations: Map<String, String> = emptyMap(),
    val startsAt: String? = null,
    val endsAt: String? = null,
    val generatorURL: String? = null,
)

fun AlertmanagerAlert.toSignal(team: String?) =
    signal("alertmanager", team, labels, annotations, status == "resolved", fingerprint, generatorURL, annotations["description"].orEmpty())

fun GrafanaAlert.toSignal(team: String?) =
    signal(
        "grafana",
        team,
        labels,
        annotations,
        status == "resolved",
        fingerprint,
        (panelURL ?: dashboardURL ?: generatorURL)?.takeIf { it.isNotBlank() },
        annotations["description"] ?: valueString.orEmpty(),
    )

fun PostableAlert.toSignal(
    team: String?,
    now: Instant,
) = signal(
    "loki",
    team,
    labels,
    annotations,
    endsAt
        ?.let {
            runCatching { Instant.parse(it) }.getOrNull()
        }?.isBefore(now) == true,
    null,
    generatorURL,
    annotations["description"].orEmpty(),
)

private fun signal(
    source: String,
    team: String?,
    labels: Map<String, String>,
    annotations: Map<String, String>,
    resolved: Boolean,
    fingerprint: String?,
    externalUrl: String?,
    description: String,
) = AlertSignal(
    title = annotations["summary"] ?: labels["alertname"] ?: "Alert",
    severity = severityOf(labels["severity"]) ?: AlertSignal.DEFAULT_SEVERITY,
    alertLabels = listOfNotNull(team?.takeIf { it.isNotBlank() } ?: labels["team"]),
    source = source,
    fingerprint = fingerprint?.takeIf { it.isNotBlank() },
    status = if (resolved) AlertStatus.RESOLVED else AlertStatus.FIRING,
    description = description,
    labels = labels,
    externalUrl = externalUrl,
    runbookUrl = annotations["runbook_url"],
)

/** Null for a word that Mayday does not know. */
private fun severityOf(s: String?): Severity? =
    when (s?.lowercase()) {
        "critical", "page", "p1", "sev1", "fatal" -> Severity.SEV1
        "high", "error", "major", "p2", "sev2" -> Severity.SEV2
        "warning", "warn", "medium", "p3", "sev3" -> Severity.SEV3
        "low", "minor", "p4", "sev4" -> Severity.SEV4
        "info", "informational", "p5", "sev5" -> Severity.SEV5
        else -> null
    }
