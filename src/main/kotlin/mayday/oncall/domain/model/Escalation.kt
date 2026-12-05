package mayday.oncall.domain.model

import java.time.Instant
import java.util.UUID

/** The escalation of one alert. [id] is the alert id. [level] is the 0-based index of the level paged last. */
data class Escalation(
    val id: UUID,
    val teamId: UUID,
    val policyId: UUID,
    val status: EscalationStatus,
    val level: Int = 0,
    val cycle: Int = 0,
    val nextAt: Instant? = null,
    val pages: List<EscalationPage> = emptyList(),
    val startedAt: Instant,
    val updatedAt: Instant,
    val version: Long = 1,
)
