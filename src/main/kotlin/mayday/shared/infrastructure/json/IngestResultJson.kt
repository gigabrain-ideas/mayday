package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.alerting.domain.model.IngestResult

@Serializable
data class IngestResultJson(
    val alert: AlertJson,
    val created: Boolean,
    val incidentKey: String? = null,
)

fun IngestResult.toJson() = IngestResultJson(alert = alert.toJson(), created = created, incidentKey = incidentKey)
