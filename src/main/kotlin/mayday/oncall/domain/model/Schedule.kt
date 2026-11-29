package mayday.oncall.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

/**
 * A rotation of team members. Shift k starts at [rotationStart] + k × [shiftLength] [shiftUnit], counted in [timeZone],
 * so a weekly handoff at 09:00 stays at 09:00 local time across daylight saving changes.
 */
@Serializable
data class Schedule(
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
