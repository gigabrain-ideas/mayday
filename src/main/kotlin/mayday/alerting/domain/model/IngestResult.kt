package mayday.alerting.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class IngestResult(val alert: Alert, val created: Boolean, val incidentKey: String? = null)
