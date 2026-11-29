package mayday.agents.ports.secondary

import mayday.agents.domain.model.AgentConfig

interface AgentRepository {
    suspend fun get(id: String): AgentConfig?
    suspend fun list(): List<AgentConfig>
    suspend fun save(agent: AgentConfig)
    suspend fun delete(id: String)
}
