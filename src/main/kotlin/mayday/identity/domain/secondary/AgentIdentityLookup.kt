package mayday.identity.domain.secondary

import mayday.identity.domain.model.AgentIdentity
import mayday.identity.domain.model.DelegatedRun

interface AgentIdentityLookup {
    suspend fun find(agentId: String): AgentIdentity?

    /** The agent whose identity provider client is [clientId]. */
    suspend fun byClientId(clientId: String): AgentIdentity?

    /** The unfinished run of a delegation. A delegation token works only while its run is not finished. */
    suspend fun delegatedRun(delegationId: String): DelegatedRun?
}
