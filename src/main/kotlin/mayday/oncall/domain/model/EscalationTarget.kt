package mayday.oncall.domain.model

import java.util.UUID

data class EscalationTarget(
    val kind: TargetKind,
    val id: UUID,
)
