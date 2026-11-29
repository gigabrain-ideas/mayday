package mayday.agents.ports.secondary

import mayday.agents.domain.model.AgentConfig
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable

const val AGENT_CLIENTS_CACHE = "agent-clients"

/** Every token of an identity provider client asks if the client is an agent: [AGENT_CLIENTS_CACHE] keeps the answer. */
interface AgentRepository {
    suspend fun get(id: String): AgentConfig?
    suspend fun list(): List<AgentConfig>

    @Cacheable(AGENT_CLIENTS_CACHE, key = "#clientId", sync = true)
    suspend fun byClientId(clientId: String): AgentConfig?

    @CacheEvict(AGENT_CLIENTS_CACHE, allEntries = true)
    suspend fun save(agent: AgentConfig)

    @CacheEvict(AGENT_CLIENTS_CACHE, allEntries = true)
    suspend fun delete(id: String)
}
