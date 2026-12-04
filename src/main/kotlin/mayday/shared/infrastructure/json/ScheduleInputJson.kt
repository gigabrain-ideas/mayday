package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ShiftUnit

@Serializable
data class ScheduleInputJson(
    val teamIds: List<String> = emptyList(),
    val name: String,
    val timeZone: String = "UTC",
    val rotationStart: Ts,
    val shiftLength: Int = 1,
    val shiftUnit: ShiftUnit = ShiftUnit.WEEKS,
    val participants: List<String> = emptyList(),
    val description: String = "",
)

fun ScheduleInput.toJson() = ScheduleInputJson(
    teamIds = teamIds, name = name, timeZone = timeZone, rotationStart = rotationStart, shiftLength = shiftLength,
    shiftUnit = shiftUnit, participants = participants, description = description,
)

fun ScheduleInputJson.toDomain() = ScheduleInput(
    teamIds = teamIds, name = name, timeZone = timeZone, rotationStart = rotationStart, shiftLength = shiftLength,
    shiftUnit = shiftUnit, participants = participants, description = description,
)
