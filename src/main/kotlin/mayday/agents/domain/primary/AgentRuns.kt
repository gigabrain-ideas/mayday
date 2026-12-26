package mayday.agents.domain.primary

import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.ClaimedRun
import mayday.agents.domain.model.SubjectKind
import mayday.organization.domain.model.Principal
import java.time.Duration
import java.util.UUID

/** The life of agent runs after their invocation: pull agents claim and report, people approve, cancel and reject. */
interface AgentRuns {
    /** A pull agent takes up to [limit] queued runs: 1 to 50, or 5 when it states none. A push agent is refused: Mayday delivers its runs. */
    suspend fun claim(limit: Int? = null): List<ClaimedRun>

    suspend fun complete(
        runId: UUID,
        success: Boolean,
        output: String,
        error: String,
    ): AgentRun

    suspend fun progress(
        runId: UUID,
        text: String,
    ): AgentRun

    suspend fun cancel(runId: UUID): AgentRun

    /**
     * A person accepts the patch of an agent. Only then the run is SUCCEEDED. Agents, delegated tokens and system calls cannot approve,
     * so the decision is always a recorded human decision.
     */
    suspend fun approve(runId: UUID): AgentRun

    suspend fun reject(
        runId: UUID,
        reason: String,
    ): AgentRun

    /** Marks runs that stopped reporting as failed so the queue does not grow without bound. */
    suspend fun reapStale(maxAge: Duration)
}
