package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ShiftUnit
import mayday.shared.infrastructure.json.Ts

@Serializable
data class ScheduleDocument(
    val id: String,
    val teamId: String,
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

fun Schedule.toDocument() = ScheduleDocument(
    id = id, teamId = teamId, name = name, timeZone = timeZone, rotationStart = rotationStart, shiftLength = shiftLength,
    shiftUnit = shiftUnit, participants = participants, description = description, createdAt = createdAt, updatedAt = updatedAt,
    version = version,
)

fun ScheduleDocument.toDomain() = Schedule(
    id = id, teamId = teamId, name = name, timeZone = timeZone, rotationStart = rotationStart, shiftLength = shiftLength,
    shiftUnit = shiftUnit, participants = participants, description = description, createdAt = createdAt, updatedAt = updatedAt,
    version = version,
)
