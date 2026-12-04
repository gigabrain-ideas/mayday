package mayday.runbooks.domain.secondary

import mayday.runbooks.domain.model.Runbook

interface RunbookRepository {
    suspend fun get(id: String): Runbook?

    suspend fun byTeam(teamId: String): List<Runbook>

    suspend fun save(
        runbook: Runbook,
        expectedVersion: Long?,
    )

    suspend fun delete(id: String)
}
