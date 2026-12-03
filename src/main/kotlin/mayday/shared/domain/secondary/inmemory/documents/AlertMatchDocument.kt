package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.runbooks.domain.model.AlertMatch

@Serializable
data class AlertMatchDocument(
    val source: String = "",
    val labels: Map<String, String> = emptyMap(),
    val fingerprint: String = "",
)

fun AlertMatch.toDocument() = AlertMatchDocument(source = source, labels = labels, fingerprint = fingerprint)

fun AlertMatchDocument.toDomain() = AlertMatch(source = source, labels = labels, fingerprint = fingerprint)
