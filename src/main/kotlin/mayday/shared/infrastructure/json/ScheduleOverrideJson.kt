package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.ScheduleOverride

@Serializable
data class ScheduleOverrideJson(
    val id: Id,
    val scheduleId: Id,
    val teamIds: List<Id> = emptyList(),
    val userId: Id,
    val startsAt: Ts,
    val endsAt: Ts,
    val reason: String = "",
    val createdBy: Id,
    val createdAt: Ts,
    val canRemove: Boolean? = null,
)

fun ScheduleOverride.toJson(canRemove: Boolean? = null) =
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
        canRemove = canRemove,
    )
