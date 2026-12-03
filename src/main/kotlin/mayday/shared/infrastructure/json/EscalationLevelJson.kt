package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.escalation.domain.model.EscalationLevel

@Serializable
data class EscalationLevelJson(
    val delayMinutes: Int,
    val targets: List<EscalationTargetJson>,
)

fun EscalationLevel.toJson() = EscalationLevelJson(delayMinutes = delayMinutes, targets = targets.map { it.toJson() })

fun EscalationLevelJson.toDomain() = EscalationLevel(delayMinutes = delayMinutes, targets = targets.map { it.toDomain() })
