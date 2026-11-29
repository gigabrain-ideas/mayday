package mayday.oncall.domain.model

import java.time.Instant

data class ScheduleInput(
    val teamId: String = "",
    val name: String,
    val timeZone: String = "UTC",
    val rotationStart: Instant,
    val shiftLength: Int = 1,
    val shiftUnit: ShiftUnit = ShiftUnit.WEEKS,
    val participants: List<String> = emptyList(),
    val description: String = "",
)
