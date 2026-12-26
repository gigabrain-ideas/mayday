package mayday.organization.domain.model

/** What the caller can do with a team. */
data class TeamPermissions(
    val manageMembers: Boolean,
    /** Create schedules and change escalation policies. */
    val manageOnCall: Boolean,
)
