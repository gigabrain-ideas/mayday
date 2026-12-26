package mayday.alerting.domain.model

import mayday.shared.domain.model.Severity
import java.util.UUID

data class AlertSignal(
    val title: String,
    val severity: Severity = DEFAULT_SEVERITY,
    /** The alert labels of the teams, as monitoring systems send them in the `team` label. */
    val alertLabels: List<String> = emptyList(),
    /** Blank counts as [DEFAULT_SOURCE]. */
    val source: String = DEFAULT_SOURCE,
    val fingerprint: String? = null,
    val status: AlertStatus = AlertStatus.FIRING,
    val description: String = "",
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
    /** The runbook of the alert rule, from the runbook_url annotation. Only http and https links are kept. */
    val runbookUrl: String? = null,
    /** The ids of the teams, for callers inside Mayday. */
    val teamIds: List<UUID> = emptyList(),
) {
    companion object {
        /** The severity of a signal that names none, or one that Mayday does not know. */
        val DEFAULT_SEVERITY = Severity.SEV3
        const val DEFAULT_SOURCE = "api"
    }
}

private val WEB_LINK = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)

/** The runbook link when it is a web link, so a page cannot run script from it. */
val AlertSignal.safeRunbookUrl: String? get() = runbookUrl?.trim()?.takeIf { it.length <= 2048 && WEB_LINK.matches(it) }
