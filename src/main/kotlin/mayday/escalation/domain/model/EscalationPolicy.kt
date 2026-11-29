package mayday.escalation.domain.model

import java.time.Instant

data class EscalationPolicy(
    val id: String,
    val teamId: String,
    val name: String,
    val description: String = "",
    val levels: List<EscalationLevel>,
    val repeat: Int = 0,
    val teamDefault: Boolean = false,
    val createdAt: Instant,
    val updatedAt: Instant,
    val version: Long = 1,
)
