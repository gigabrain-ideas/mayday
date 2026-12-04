package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.TargetKind

@Serializable
data class EscalationTargetDocument(
    val kind: TargetKind,
    val id: String,
)

fun EscalationTarget.toDocument() = EscalationTargetDocument(kind = kind, id = id)

fun EscalationTargetDocument.toDomain() = EscalationTarget(kind = kind, id = id)
