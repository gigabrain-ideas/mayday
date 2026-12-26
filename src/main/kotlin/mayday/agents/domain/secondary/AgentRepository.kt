package mayday.agents.domain.secondary

import mayday.agents.domain.model.Agent
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable
import java.util.UUID

const val AGENT_CLIENTS_CACHE = "agent-clients"

/** Every token of an identity provider client asks if the client is an agent: [AGENT_CLIENTS_CACHE] keeps the answer. */
interface AgentRepository {
    suspend fun get(id: UUID): Agent?

    /** In creation order: the triggers of an alert start runs in this order. */
    suspend fun list(): List<Agent>

    @Cacheable(AGENT_CLIENTS_CACHE, key = "#clientId", sync = true)
    suspend fun byClientId(clientId: String): Agent?

    @CacheEvict(AGENT_CLIENTS_CACHE, allEntries = true)
    suspend fun save(agent: Agent)

    /** Fails with Conflict when a run refers to the agent, or anything that keeps who did it: history, settings, runbooks, postmortems. */
    @CacheEvict(AGENT_CLIENTS_CACHE, allEntries = true)
    suspend fun delete(id: UUID)
}
