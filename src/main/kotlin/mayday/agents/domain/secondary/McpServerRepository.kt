package mayday.agents.domain.secondary

import mayday.agents.domain.model.McpServerConfig
import java.util.UUID

interface McpServerRepository {
    suspend fun get(id: UUID): McpServerConfig?

    /** In creation order. */
    suspend fun list(): List<McpServerConfig>

    suspend fun save(server: McpServerConfig)

    suspend fun delete(id: UUID)
}
