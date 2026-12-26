package mayday.runbooks.domain.secondary

import mayday.runbooks.domain.model.Runbook
import java.util.UUID

interface RunbookRepository {
    suspend fun get(id: UUID): Runbook?

    /** In creation order. */
    suspend fun byTeam(teamId: UUID): List<Runbook>

    suspend fun save(
        runbook: Runbook,
        expectedVersion: Long?,
    )

    /** Fails with Conflict when a run or a resolved alert refers to the runbook. */
    suspend fun delete(id: UUID)
}
