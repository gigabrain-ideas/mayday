package mayday.runbooks.domain.model

import java.time.Instant
import java.util.UUID

/** One person who approved the current text of a runbook. */
data class RunbookApproval(
    val userId: UUID,
    val at: Instant,
)
