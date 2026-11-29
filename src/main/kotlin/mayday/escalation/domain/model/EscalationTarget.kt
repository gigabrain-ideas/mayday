package mayday.escalation.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class EscalationTarget(val kind: TargetKind, val id: String)
