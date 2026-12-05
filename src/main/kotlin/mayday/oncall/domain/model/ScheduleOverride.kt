package mayday.oncall.domain.model

import java.time.Instant
import java.util.UUID

/** [userId] covers the schedule from [startsAt] (inclusive) to [endsAt] (exclusive). A later override wins over an earlier one. */
data class ScheduleOverride(
    val id: UUID,
    val scheduleId: UUID,
    /** The teams of the schedule. */
    val teamIds: List<UUID>,
    val userId: UUID,
    val startsAt: Instant,
    val endsAt: Instant,
    val reason: String = "",
    val createdBy: UUID,
    val createdAt: Instant,
)
