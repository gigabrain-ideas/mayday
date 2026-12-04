package mayday.oncall.domain.model

data class ScheduleInput(
    /** Team ids or slugs. On update an empty list keeps the teams. */
    val teamIds: List<String> = emptyList(),
    val name: String,
    val timeZone: String = "UTC",
    val rotations: List<ScheduleRotation> = emptyList(),
    val description: String = "",
)
