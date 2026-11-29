package mayday.escalation.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

@Serializable
data class EscalationPolicy(
    val id: String,
    val teamId: String,
    val name: String,
    val description: String = "",
    val levels: List<EscalationLevel>,
    val repeat: Int = 0,
    val teamDefault: Boolean = false,
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)
