package mayday.runbooks.domain.secondary

import mayday.runbooks.domain.model.Runbook
import java.util.UUID

interface RunbookRepository {
    suspend fun get(id: UUID): Runbook?

    suspend fun byTeam(teamId: UUID): List<Runbook>

    suspend fun save(
        runbook: Runbook,
        expectedVersion: Long?,
    )

    suspend fun delete(id: UUID)
}
