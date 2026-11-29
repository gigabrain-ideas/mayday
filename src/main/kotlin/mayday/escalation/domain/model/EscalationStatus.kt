package mayday.escalation.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class EscalationStatus { ACTIVE, ACKNOWLEDGED, RESOLVED, EXHAUSTED, CANCELLED }
