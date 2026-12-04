package mayday.agents.domain.secondary

import mayday.agents.domain.model.AgentRun

interface RunRepository {
    suspend fun get(id: String): AgentRun?

    suspend fun save(
        run: AgentRun,
        expectedVersion: Long?,
    )

    suspend fun bySubject(subjectId: String): List<AgentRun>

    suspend fun recent(limit: Int): List<AgentRun>

    /** Atomically move up to [limit] QUEUED runs of [agentId] to DISPATCHED and return them. */
    suspend fun claim(
        agentId: String,
        limit: Int,
        at: java.time.Instant,
    ): List<AgentRun>

    suspend fun active(): List<AgentRun>

    suspend fun byDelegation(delegationId: String): AgentRun?
}
