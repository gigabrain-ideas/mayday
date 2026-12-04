package mayday.alerting.domain.model

import mayday.shared.domain.model.Severity

data class AlertSignal(
    val title: String,
    val severity: Severity = Severity.SEV3,
    /** Team id or slug. */
    val team: String = "",
    val source: String = "api",
    val fingerprint: String? = null,
    val status: AlertStatus = AlertStatus.FIRING,
    val description: String = "",
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
    /** More teams (ids or slugs) that own the alert besides [team]. */
    /** The runbook of the alert rule, from the runbook_url annotation. Only http and https links are kept. */
    val runbookUrl: String? = null,
    val teams: List<String> = emptyList(),
) {
    /** All teams, [team] first, without repeats. */
    val teamRefs: List<String> get() = (listOf(team) + teams).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}

private val WEB_LINK = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)

/** The runbook link when it is a web link, so a page cannot run script from it. */
val AlertSignal.safeRunbookUrl: String? get() = runbookUrl?.trim()?.takeIf { it.length <= 2048 && WEB_LINK.matches(it) }
