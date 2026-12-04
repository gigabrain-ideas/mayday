package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.DailyWindow
import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.SchedulePeriod
import mayday.oncall.domain.model.ScheduleRotation
import mayday.shared.domain.model.Invalid
import java.time.LocalTime
import java.time.format.DateTimeParseException

@Serializable
data class ScheduleJson(
    val id: String,
    val teamIds: List<String> = emptyList(),
    val name: String,
    val timeZone: String = "UTC",
    val rotations: List<ScheduleRotationJson> = emptyList(),
    val description: String = "",
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)

@Serializable
data class ScheduleRotationJson(
    val name: String = "",
    val startsAt: Ts,
    val periodLength: Int = 1,
    val periodUnit: PeriodUnit = PeriodUnit.WEEKS,
    val participants: List<String> = emptyList(),
    val windows: List<DailyWindowJson> = emptyList(),
)

/** Local times as HH:mm. */
@Serializable
data class DailyWindowJson(
    val start: String,
    val end: String,
)

@Serializable
data class SchedulePeriodJson(
    val scheduleId: String,
    val userId: String? = null,
    val startsAt: Ts,
    val endsAt: Ts,
    val overrideId: String? = null,
    val rotation: Int? = null,
)

fun Schedule.toJson() = ScheduleJson(id, teamIds, name, timeZone, rotations.map { it.toJson() }, description, createdAt, updatedAt, version)

fun ScheduleRotation.toJson() =
    ScheduleRotationJson(
        name,
        startsAt,
        periodLength,
        periodUnit,
        participants,
        windows.map {
            DailyWindowJson(it.start.hhmm(), it.end.hhmm())
        },
    )

fun ScheduleRotationJson.toDomain() =
    ScheduleRotation(
        name,
        startsAt,
        periodLength,
        periodUnit,
        participants,
        windows.map {
            DailyWindow(time(it.start), time(it.end))
        },
    )

fun SchedulePeriod.toJson() = SchedulePeriodJson(scheduleId, userId, startsAt, endsAt, overrideId, rotation)

private fun LocalTime.hhmm() = "%02d:%02d".format(hour, minute)

private fun time(s: String): LocalTime =
    try {
        LocalTime.parse(s.trim())
    } catch (e: DateTimeParseException) {
        throw Invalid("'$s' is not a time of day (HH:mm)")
    }
