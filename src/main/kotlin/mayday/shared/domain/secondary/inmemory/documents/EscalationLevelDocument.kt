package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.escalation.domain.model.EscalationLevel

@Serializable
data class EscalationLevelDocument(
    val delayMinutes: Int,
    val targets: List<EscalationTargetDocument>,
)

fun EscalationLevel.toDocument() = EscalationLevelDocument(delayMinutes = delayMinutes, targets = targets.map { it.toDocument() })

fun EscalationLevelDocument.toDomain() = EscalationLevel(delayMinutes = delayMinutes, targets = targets.map { it.toDomain() })
