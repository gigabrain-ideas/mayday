package mayday.alerting.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class AlertStatus { FIRING, ACKNOWLEDGED, RESOLVED }
