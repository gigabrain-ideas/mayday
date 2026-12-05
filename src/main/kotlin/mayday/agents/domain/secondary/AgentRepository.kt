package mayday.agents.domain.secondary

import mayday.agents.domain.model.Agent
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable
import java.util.UUID

const val AGENT_CLIENTS_CACHE = "agent-clients"

/** Every token of an identity provider client asks if the client is an agent: [AGENT_CLIENTS_CACHE] keeps the answer. */
interface AgentRepository {
    suspend fun get(id: UUID): Agent?

    suspend fun list(): List<Agent>

    @Cacheable(AGENT_CLIENTS_CACHE, key = "#clientId", sync = true)
    suspend fun byClientId(clientId: String): Agent?

    @CacheEvict(AGENT_CLIENTS_CACHE, allEntries = true)
    suspend fun save(agent: Agent)

    @CacheEvict(AGENT_CLIENTS_CACHE, allEntries = true)
    suspend fun delete(id: UUID)
}
