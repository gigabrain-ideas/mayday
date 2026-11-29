package mayday.escalation.domain.model


data class EscalationPolicyInput(
    val teamId: String = "",
    val name: String,
    val description: String = "",
    val levels: List<EscalationLevel> = emptyList(),
    val repeat: Int = 0,
    val teamDefault: Boolean = false,
)
