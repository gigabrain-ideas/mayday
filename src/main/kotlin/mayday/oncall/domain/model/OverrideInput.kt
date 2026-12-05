package mayday.oncall.domain.model

import java.time.Instant
import java.util.UUID

data class OverrideInput(
    val scheduleId: UUID,
    val userId: UUID,
    val startsAt: Instant,
    val endsAt: Instant,
    val reason: String = "",
)
