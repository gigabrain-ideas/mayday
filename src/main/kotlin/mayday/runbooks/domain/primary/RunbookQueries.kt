package mayday.runbooks.domain.primary

import mayday.runbooks.domain.model.Runbook
import java.util.UUID

/** Reads of runbooks. They carry no domain rule, so they go straight to storage. */
interface RunbookQueries {
    /** The runbooks of the team, by title. */
    suspend fun list(teamId: UUID): List<Runbook>

    suspend fun get(id: UUID): Runbook
}
