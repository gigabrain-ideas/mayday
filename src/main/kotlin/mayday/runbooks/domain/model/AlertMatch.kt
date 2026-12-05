package mayday.runbooks.domain.model

import mayday.alerting.domain.model.Alert

/** The type of alert that a runbook covers. Every given criterion must hold. An empty criterion matches all alerts. */
data class AlertMatch(
    val source: String = "",
    val labels: Map<String, String> = emptyMap(),
    /** Fingerprint pattern. `*` matches any text. */
    val fingerprint: String = "",
) {
    val criteria: Int get() = (if (source.isNotBlank()) 1 else 0) + labels.size + (if (fingerprint.isNotBlank()) 1 else 0)

    fun matches(alert: Alert): Boolean =
        (source.isBlank() || source.equals(alert.source, ignoreCase = true)) &&
            labels.all { (k, v) -> alert.labels[k] == v } &&
            (fingerprint.isBlank() || pattern.matches(alert.fingerprint))

    private val pattern by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Regex(fingerprint.split('*').joinToString(".*") { Regex.escape(it) })
    }
}
