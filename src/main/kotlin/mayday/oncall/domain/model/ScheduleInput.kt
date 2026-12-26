package mayday.oncall.domain.model

import java.util.UUID

data class ScheduleInput(
    /** Team ids. On update an empty list keeps the teams. */
    val teamIds: List<UUID> = emptyList(),
    val name: String,
    val timeZone: String = "UTC",
    /** On update an empty list keeps the rotations. */
    val rotations: List<ScheduleRotation> = emptyList(),
    /** On update null keeps the description. */
    val description: String? = null,
)
