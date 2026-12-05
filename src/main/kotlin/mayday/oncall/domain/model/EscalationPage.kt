package mayday.oncall.domain.model

import java.time.Instant
import java.util.UUID

/** [level] is 1-based. [userIds] is empty when the level reached nobody. */
data class EscalationPage(
    val at: Instant,
    val level: Int,
    val cycle: Int,
    val userIds: List<UUID> = emptyList(),
    val manual: Boolean = false,
    val failed: Boolean = false,
)
