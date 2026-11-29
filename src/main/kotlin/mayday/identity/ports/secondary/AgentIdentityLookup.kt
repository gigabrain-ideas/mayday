package mayday.identity.ports.secondary

import mayday.identity.domain.model.AgentIdentity

interface AgentIdentityLookup {
    suspend fun find(agentId: String): AgentIdentity?

    /** True while the run exists and has not finished. A delegated token bound to a run works only then. */
    suspend fun runActive(runId: String): Boolean
}
