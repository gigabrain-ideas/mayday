package mayday.agents.domain.primary

import mayday.agents.domain.model.McpServerInput
import mayday.agents.domain.model.McpServerView
import mayday.organization.domain.model.Principal
import java.util.UUID

/** The remote MCP servers whose tools the built-in agent calls. */
interface McpServers {
    suspend fun mcpServers(): List<McpServerView>

    /** Creates the server when [id] is null. A null credential keeps the stored one, an empty credential removes it. */
    suspend fun saveMcpServer(
        id: UUID?,
        input: McpServerInput,
    ): McpServerView

    suspend fun deleteMcpServer(id: UUID)
}
