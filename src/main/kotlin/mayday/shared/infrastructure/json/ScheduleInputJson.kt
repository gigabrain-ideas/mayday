package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.ScheduleInput

@Serializable
data class ScheduleInputJson(
    val teamIds: List<String> = emptyList(),
    val name: String,
    val timeZone: String = "UTC",
    val rotations: List<ScheduleRotationJson> = emptyList(),
    val description: String = "",
)

fun ScheduleInput.toJson() = ScheduleInputJson(teamIds, name, timeZone, rotations.map { it.toJson() }, description)

fun ScheduleInputJson.toDomain() = ScheduleInput(teamIds, name, timeZone, rotations.map { it.toDomain() }, description)
