package mayday.runbooks.domain.model

import kotlinx.serialization.Serializable
import mayday.alerting.domain.model.Alert

/** The type of alert that a runbook covers. Every given criterion must hold. An empty criterion matches all alerts. */
@Serializable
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
            (fingerprint.isBlank() || glob(fingerprint).matches(alert.fingerprint))

    private fun glob(p: String) = Regex(p.split('*').joinToString(".*") { Regex.escape(it) })
}
