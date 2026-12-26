package mayday.agents.domain.secondary

import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.RunStatus
import java.util.UUID

interface RunRepository {
    suspend fun get(id: UUID): AgentRun?

    suspend fun save(
        run: AgentRun,
        expectedVersion: Long?,
    )

    /** In no order. */
    suspend fun bySubject(subjectId: UUID): List<AgentRun>

    /** Newest first. */
    suspend fun recent(limit: Int): List<AgentRun>

    /** Atomically move up to [limit] QUEUED runs of [agentId] to DISPATCHED and return them. */
    suspend fun claim(
        agentId: UUID,
        limit: Int,
        at: java.time.Instant,
    ): List<AgentRun>

    /** The runs with an active [RunStatus], in no order. */
    suspend fun active(): List<AgentRun>

    suspend fun byDelegation(delegationId: String): AgentRun?
}
