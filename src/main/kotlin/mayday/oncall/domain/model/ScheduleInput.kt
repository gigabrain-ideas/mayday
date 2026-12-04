package mayday.oncall.domain.model

import java.time.Instant

data class ScheduleInput(
    /** Team ids or slugs. On update an empty list keeps the teams. */
    val teamIds: List<String> = emptyList(),
    val name: String,
    val timeZone: String = "UTC",
    val rotationStart: Instant,
    val shiftLength: Int = 1,
    val shiftUnit: ShiftUnit = ShiftUnit.WEEKS,
    val participants: List<String> = emptyList(),
    val description: String = "",
)
