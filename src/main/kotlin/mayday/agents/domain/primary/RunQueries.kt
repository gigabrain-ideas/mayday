package mayday.agents.domain.primary

import mayday.agents.domain.model.AgentRun

/** Reads of agent runs. They carry no domain rule, so they go straight to storage. */
interface RunQueries {
    /** Newest first. */
    suspend fun runsFor(subjectId: String): List<AgentRun>

    suspend fun recentRuns(limit: Int): List<AgentRun>

    suspend fun run(id: String): AgentRun
}
