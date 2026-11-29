package mayday.alerting.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Severity

@Serializable
data class AlertSignal(
    val title: String,
    val severity: Severity = Severity.SEV3,
    val team: String,
    val source: String = "api",
    val fingerprint: String? = null,
    val status: AlertStatus = AlertStatus.FIRING,
    val description: String = "",
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
)
