package mayday.oncall.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

/** [userId] covers the schedule from [startsAt] (inclusive) to [endsAt] (exclusive). A later override wins over an earlier one. */
@Serializable
data class ScheduleOverride(
    val id: String,
    val scheduleId: String,
    val teamId: String,
    val userId: String,
    val startsAt: Ts,
    val endsAt: Ts,
    val reason: String = "",
    val createdBy: String,
    val createdAt: Ts,
)
