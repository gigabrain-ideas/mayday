package mayday.oncall.domain.model

import java.util.UUID

data class ScheduleInput(
    /** Team ids. On update an empty list keeps the teams. */
    val teamIds: List<UUID> = emptyList(),
    val name: String,
    val timeZone: String = "UTC",
    val rotations: List<ScheduleRotation> = emptyList(),
    val description: String = "",
)
