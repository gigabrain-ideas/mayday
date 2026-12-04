package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ShiftUnit

@Serializable
data class ScheduleJson(
    val id: String,
    val teamIds: List<String> = emptyList(),
    val name: String,
    val timeZone: String = "UTC",
    val rotationStart: Ts,
    val shiftLength: Int = 1,
    val shiftUnit: ShiftUnit = ShiftUnit.WEEKS,
    val participants: List<String> = emptyList(),
    val description: String = "",
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)

fun Schedule.toJson() = ScheduleJson(
    id = id, teamIds = teamIds, name = name, timeZone = timeZone, rotationStart = rotationStart, shiftLength = shiftLength,
    shiftUnit = shiftUnit, participants = participants, description = description, createdAt = createdAt, updatedAt = updatedAt,
    version = version,
)
