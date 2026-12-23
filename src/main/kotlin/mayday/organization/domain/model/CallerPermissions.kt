package mayday.organization.domain.model

/** What the caller can do in the organization. */
data class CallerPermissions(
    val write: Boolean,
    val administer: Boolean,
)
