package mayday.oncall.domain.model

import java.util.UUID

data class EscalationPolicyInput(
    val teamId: UUID? = null,
    val name: String,
    val description: String = "",
    val levels: List<EscalationLevel> = emptyList(),
    val repeat: Int = 0,
    val teamDefault: Boolean = false,
)
