package mayday.oncall.domain.model

import java.time.Instant
import java.util.UUID

data class EscalationPolicy(
    val id: UUID,
    val teamId: UUID,
    val name: String,
    val description: String = "",
    val levels: List<EscalationLevel>,
    val repeat: Int = 0,
    val teamDefault: Boolean = false,
    val createdAt: Instant,
    val updatedAt: Instant,
    val version: Long = 1,
)
