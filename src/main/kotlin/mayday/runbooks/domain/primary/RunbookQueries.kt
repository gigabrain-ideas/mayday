package mayday.runbooks.domain.primary

import mayday.runbooks.domain.model.Runbook

/** Reads of runbooks. They carry no domain rule, so they go straight to storage. */
interface RunbookQueries {
    /** The runbooks of the team (id or slug), by title. */
    suspend fun list(teamRef: String): List<Runbook>

    suspend fun get(id: String): Runbook
}
