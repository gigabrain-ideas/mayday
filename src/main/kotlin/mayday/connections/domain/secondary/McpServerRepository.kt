package mayday.connections.domain.secondary

import mayday.connections.domain.model.McpServerConfig

interface McpServerRepository {
    suspend fun get(id: String): McpServerConfig?
    suspend fun list(): List<McpServerConfig>
    suspend fun save(server: McpServerConfig)
    suspend fun delete(id: String)
}
