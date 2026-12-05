package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.ScheduleOverride
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class ScheduleOverrideDocument(
    val id: Id,
    val scheduleId: Id,
    /** Journals before many teams per item hold only this. */
    val teamId: Id? = null,
    val teamIds: List<Id> = emptyList(),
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
        teamIds = teamIds,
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
        teamIds =
            teamIds.ifEmpty {
                listOfNotNull(teamId)
            },
        userId = userId,
        startsAt = startsAt,
        endsAt = endsAt,
        reason = reason,
        createdBy = createdBy,
        createdAt = createdAt,
    )
