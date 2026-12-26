package mayday.oncall.domain.model

/** What the caller can do with a schedule. */
data class SchedulePermissions(
    val manage: Boolean,
    val coverSelf: Boolean,
    val coverOthers: Boolean,
)
