package mayday.agents.domain.secondary

import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.RunDispatch

interface AgentDispatcher {
    /** Deliver a run to a push agent. Throws on a delivery failure. */
    suspend fun dispatch(
        agent: Agent,
        secret: String,
        dispatch: RunDispatch,
    )
}
