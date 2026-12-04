package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.ScheduleOverride

@Serializable
data class ScheduleOverrideJson(
    val id: String,
    val scheduleId: String,
    val teamIds: List<String> = emptyList(),
    val userId: String,
    val startsAt: Ts,
    val endsAt: Ts,
    val reason: String = "",
    val createdBy: String,
    val createdAt: Ts,
)

fun ScheduleOverride.toJson() =
    ScheduleOverrideJson(
        id = id,
        scheduleId = scheduleId,
        teamIds = teamIds,
        userId = userId,
        startsAt = startsAt,
        endsAt = endsAt,
        reason = reason,
        createdBy = createdBy,
        createdAt = createdAt,
    )
