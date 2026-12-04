package mayday.oncall.domain.model

data class EscalationTarget(
    val kind: TargetKind,
    val id: String,
)
