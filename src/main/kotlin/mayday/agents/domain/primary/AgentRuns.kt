package mayday.agents.domain.primary

import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.ClaimedRun
import mayday.agents.domain.model.SubjectKind
import mayday.identity.domain.model.Principal
import java.time.Duration

/** The life of agent runs after their invocation: pull agents claim and report, people approve, cancel and reject. */
interface AgentRuns {
    suspend fun runsFor(by: Principal, subjectId: String): List<AgentRun>

    suspend fun recentRuns(by: Principal, limit: Int): List<AgentRun>

    suspend fun run(by: Principal, id: String): AgentRun

    /** A pull agent takes up to [limit] queued runs. */
    suspend fun claim(by: Principal, limit: Int): List<ClaimedRun>

    suspend fun complete(by: Principal, runId: String, success: Boolean, output: String, error: String): AgentRun

    suspend fun progress(by: Principal, runId: String, text: String): AgentRun

    suspend fun cancel(by: Principal, runId: String): AgentRun

    /**
     * A person accepts the patch of an agent. Only then the run is SUCCEEDED. Agents, delegated tokens and system calls cannot approve,
     * so the decision is always a recorded human decision.
     */
    suspend fun approve(by: Principal, runId: String): AgentRun

    suspend fun reject(by: Principal, runId: String, reason: String): AgentRun

    /** Marks runs that stopped reporting as failed so the queue does not grow without bound. */
    suspend fun reapStale(maxAge: Duration)
}
