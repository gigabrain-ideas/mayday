package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.ScheduleOverride
import mayday.shared.infrastructure.json.Ts

@Serializable
data class ScheduleOverrideDocument(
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

fun ScheduleOverride.toDocument() = ScheduleOverrideDocument(
    id = id, scheduleId = scheduleId, teamId = teamId, userId = userId, startsAt = startsAt, endsAt = endsAt, reason = reason,
    createdBy = createdBy, createdAt = createdAt,
)

fun ScheduleOverrideDocument.toDomain() = ScheduleOverride(
    id = id, scheduleId = scheduleId, teamId = teamId, userId = userId, startsAt = startsAt, endsAt = endsAt, reason = reason,
    createdBy = createdBy, createdAt = createdAt,
)
