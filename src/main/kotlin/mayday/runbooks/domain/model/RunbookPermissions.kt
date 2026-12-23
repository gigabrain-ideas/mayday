package mayday.runbooks.domain.model

/** What the caller can do with a runbook in its current state. */
data class RunbookPermissions(
    val edit: Boolean,
    val approve: Boolean,
    val revoke: Boolean,
)
