package mayday.runbooks.domain.model

import java.time.Instant

/** One person who approved the current text of a runbook. */
data class RunbookApproval(
    val userId: String,
    val at: Instant,
)
