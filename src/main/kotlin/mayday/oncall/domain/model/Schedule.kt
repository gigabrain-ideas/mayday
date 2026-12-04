package mayday.oncall.domain.model

import java.time.Instant

/**
 * A rotation of team members. Shift k starts at [rotationStart] + k × [shiftLength] [shiftUnit], counted in [timeZone],
 * so a weekly handoff at 09:00 stays at 09:00 local time across daylight saving changes.
 */
data class Schedule(
    val id: String,
    /** The teams that service the schedule. At least one. */
    val teamIds: List<String>,
    val name: String,
    val timeZone: String = "UTC",
    val rotationStart: Instant,
    val shiftLength: Int = 1,
    val shiftUnit: ShiftUnit = ShiftUnit.WEEKS,
    val participants: List<String> = emptyList(),
    val description: String = "",
    val createdAt: Instant,
    val updatedAt: Instant,
    val version: Long = 1,
)
