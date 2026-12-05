package mayday.alerting.domain.model

import mayday.shared.domain.services.Crypto
import java.time.Instant
import java.util.UUID

/**
 * The definition of one type of alert: which signals it takes ([source] and [labels]), which teams own them when the signal names no team,
 * and which labels make one alert ([groupBy], the dedup scope). Signals with equal values of the [groupBy] labels are one alert.
 */
data class AlertDefinition(
    val id: UUID,
    val name: String,
    /** The teams that own the alerts of signals that name no team. At least one. */
    val teamIds: List<UUID>,
    /** Empty takes every source. */
    val source: String = "",
    /** Labels that must all be equal. */
    val labels: Map<String, String> = emptyMap(),
    /** Labels whose values identify one alert. Empty keeps the fingerprint of the signal. */
    val groupBy: List<String> = emptyList(),
    val createdAt: Instant,
    val updatedAt: Instant,
    val version: Long = 1,
) {
    val criteria: Int get() = (if (source.isEmpty()) 0 else 1) + labels.size

    fun matches(signal: AlertSignal) = (source.isEmpty() || source == signal.source) && labels.all { (k, v) -> signal.labels[k] == v }

    /** The fingerprint of [signal] in the dedup scope of this definition, or null when [groupBy] is empty. */
    fun fingerprint(signal: AlertSignal): String? {
        if (groupBy.isEmpty()) return null
        val canonical =
            buildString {
                append(id)
                groupBy.forEach { append('|').append(it).append('=').append(signal.labels[it].orEmpty()) }
            }
        return Crypto.sha256Hex(canonical).take(32)
    }
}

data class AlertDefinitionInput(
    val name: String,
    /** Team ids. */
    val teamIds: List<UUID>,
    val source: String = "",
    val labels: Map<String, String> = emptyMap(),
    val groupBy: List<String> = emptyList(),
)
