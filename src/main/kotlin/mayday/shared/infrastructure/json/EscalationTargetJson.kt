package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.TargetKind

@Serializable
data class EscalationTargetJson(
    val kind: TargetKind,
    val id: String,
)

fun EscalationTarget.toJson() = EscalationTargetJson(kind = kind, id = id)

fun EscalationTargetJson.toDomain() = EscalationTarget(kind = kind, id = id)
