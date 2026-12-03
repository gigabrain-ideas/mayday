package mayday.agents.domain.primary

import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.ClaimedRun
import mayday.agents.domain.model.SubjectKind
import mayday.identity.domain.model.Principal
import java.time.Duration

/** The life of agent runs after their invocation: pull agents claim and report, people approve, cancel and reject. */
interface AgentRuns {
    suspend fun runsFor(subjectId: String): List<AgentRun>

    suspend fun recentRuns(limit: Int): List<AgentRun>

    suspend fun run(id: String): AgentRun

    /** A pull agent takes up to [limit] queued runs. */
    suspend fun claim(limit: Int): List<ClaimedRun>

    suspend fun complete(runId: String, success: Boolean, output: String, error: String): AgentRun

    suspend fun progress(runId: String, text: String): AgentRun

    suspend fun cancel(runId: String): AgentRun

    /**
     * A person accepts the patch of an agent. Only then the run is SUCCEEDED. Agents, delegated tokens and system calls cannot approve,
     * so the decision is always a recorded human decision.
     */
    suspend fun approve(runId: String): AgentRun

    suspend fun reject(runId: String, reason: String): AgentRun

    /** Marks runs that stopped reporting as failed so the queue does not grow without bound. */
    suspend fun reapStale(maxAge: Duration)
}
