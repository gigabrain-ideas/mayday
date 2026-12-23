package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.ScheduleOverride
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class ScheduleOverrideDocument(
    val id: Id,
    val scheduleId: Id,
    val userId: Id,
    val startsAt: Ts,
    val endsAt: Ts,
    val reason: String = "",
    val createdBy: Id,
    val createdAt: Ts,
)

fun ScheduleOverride.toDocument() =
    ScheduleOverrideDocument(
        id = id,
        scheduleId = scheduleId,
        userId = userId,
        startsAt = startsAt,
        endsAt = endsAt,
        reason = reason,
        createdBy = createdBy,
        createdAt = createdAt,
    )

fun ScheduleOverrideDocument.toDomain() =
    ScheduleOverride(
        id = id,
        scheduleId = scheduleId,
        userId = userId,
        startsAt = startsAt,
        endsAt = endsAt,
        reason = reason,
        createdBy = createdBy,
        createdAt = createdAt,
    )
