package mayday.alerting.domain.model

data class IngestResult(
    val alert: Alert,
    val created: Boolean,
    val incidentKey: String? = null,
)
