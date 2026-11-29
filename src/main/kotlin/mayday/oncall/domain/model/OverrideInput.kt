package mayday.oncall.domain.model

import java.time.Instant

data class OverrideInput(
    val scheduleId: String,
    val userId: String,
    val startsAt: Instant,
    val endsAt: Instant,
    val reason: String = "",
)
