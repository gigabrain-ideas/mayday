package mayday.agents.ports.secondary

import mayday.agents.domain.model.AgentConfig
import mayday.agents.domain.model.DispatchPayload

interface AgentDispatcher {
    /** Deliver a run to a push agent. Throws on a delivery failure. */
    suspend fun dispatch(agent: AgentConfig, secret: String, payload: DispatchPayload)
}
