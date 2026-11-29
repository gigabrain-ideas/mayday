package mayday.oncall.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

@Serializable
data class ScheduleInput(
    val teamId: String = "",
    val name: String,
    val timeZone: String = "UTC",
    val rotationStart: Ts,
    val shiftLength: Int = 1,
    val shiftUnit: ShiftUnit = ShiftUnit.WEEKS,
    val participants: List<String> = emptyList(),
    val description: String = "",
)
