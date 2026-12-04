package mayday.oncall.domain.model

import java.time.Instant

/** [userId] covers the schedule from [startsAt] (inclusive) to [endsAt] (exclusive). A later override wins over an earlier one. */
data class ScheduleOverride(
    val id: String,
    val scheduleId: String,
    /** The teams of the schedule. */
    val teamIds: List<String>,
    val userId: String,
    val startsAt: Instant,
    val endsAt: Instant,
    val reason: String = "",
    val createdBy: String,
    val createdAt: Instant,
)
