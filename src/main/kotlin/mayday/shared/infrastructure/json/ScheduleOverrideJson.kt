package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.ScheduleOverrideView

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
)

fun ScheduleOverrideView.toJson() =
    ScheduleOverrideJson(
        id = override.id,
        scheduleId = override.scheduleId,
        teamIds = teamIds,
        userId = override.userId,
        startsAt = override.startsAt,
        endsAt = override.endsAt,
        reason = override.reason,
        createdBy = override.createdBy,
        createdAt = override.createdAt,
    )
