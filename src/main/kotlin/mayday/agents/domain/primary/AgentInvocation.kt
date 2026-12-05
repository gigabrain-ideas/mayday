package mayday.agents.domain.primary

import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.SubjectKind
import mayday.organization.domain.model.Principal
import java.util.UUID

/** A person invokes an agent for an action on an incident or an alert. */
interface AgentInvocation {
    /**
     * Starts the run and returns at once. The agent acts on behalf of [by], so the RBAC of that person applies to every change.
     * Without [agentId], the first agent that can do [action] takes the run.
     */
    suspend fun invoke(
        action: AgentAction,
        subjectKind: SubjectKind,
        subjectId: UUID,
        agentId: UUID? = null,
        prompt: String = "",
    ): AgentRun
}
