package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.DailyWindow
import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleRotation
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts
import java.time.LocalTime

@Serializable
data class ScheduleDocument(
    val id: Id,
    /** Journals before many teams per item hold only this. */
    val teamId: Id? = null,
    val teamIds: List<Id> = emptyList(),
    val name: String,
    val timeZone: String = "UTC",
    val rotations: List<ScheduleRotationDocument>? = null,
    /** Journals before rotations hold one rotation in these fields. */
    val rotationStart: Ts? = null,
    val shiftLength: Int = 1,
    val shiftUnit: PeriodUnit = PeriodUnit.WEEKS,
    val participants: List<Id> = emptyList(),
    val description: String = "",
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)

@Serializable
data class ScheduleRotationDocument(
    val name: String = "",
    val startsAt: Ts,
    val periodLength: Int = 1,
    val periodUnit: PeriodUnit = PeriodUnit.WEEKS,
    val participants: List<Id> = emptyList(),
    /** Seconds of the day: start and end of each window. */
    val windows: List<List<Int>> = emptyList(),
)

fun Schedule.toDocument() =
    ScheduleDocument(
        id = id,
        teamIds = teamIds,
        name = name,
        timeZone = timeZone,
        description = description,
        createdAt = createdAt,
        updatedAt = updatedAt,
        version = version,
        rotations =
            rotations.map { r ->
                ScheduleRotationDocument(
                    r.name,
                    r.startsAt,
                    r.periodLength,
                    r.periodUnit,
                    r.participants,
                    r.windows.map {
                        listOf(it.start.toSecondOfDay(), it.end.toSecondOfDay())
                    },
                )
            },
    )

fun ScheduleDocument.toDomain() =
    Schedule(
        id = id,
        teamIds = teamIds.ifEmpty { listOfNotNull(teamId) },
        name = name,
        timeZone = timeZone,
        description = description,
        createdAt = createdAt,
        updatedAt = updatedAt,
        version = version,
        rotations =
            rotations?.map { r ->
                ScheduleRotation(
                    r.name,
                    r.startsAt,
                    r.periodLength,
                    r.periodUnit,
                    r.participants,
                    r.windows.map {
                        DailyWindow(LocalTime.ofSecondOfDay(it[0].toLong()), LocalTime.ofSecondOfDay(it[1].toLong()))
                    },
                )
            } ?: listOfNotNull(rotationStart?.let { ScheduleRotation("", it, shiftLength, shiftUnit, participants) }),
    )
