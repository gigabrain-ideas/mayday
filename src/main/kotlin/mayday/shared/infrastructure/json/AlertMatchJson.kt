package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.runbooks.domain.model.AlertMatch

@Serializable
data class AlertMatchJson(
    val source: String = "",
    val labels: Map<String, String> = emptyMap(),
    val fingerprint: String = "",
)

fun AlertMatch.toJson() = AlertMatchJson(source = source, labels = labels, fingerprint = fingerprint)

fun AlertMatchJson.toDomain() = AlertMatch(source = source, labels = labels, fingerprint = fingerprint)
