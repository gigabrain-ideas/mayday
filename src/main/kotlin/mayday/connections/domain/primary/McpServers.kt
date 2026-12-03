package mayday.connections.domain.primary

import mayday.connections.domain.model.McpServerInput
import mayday.connections.domain.model.McpServerView
import mayday.identity.domain.model.Principal

/** The remote MCP servers whose tools the built-in agent calls. */
interface McpServers {
    suspend fun mcpServers(by: Principal): List<McpServerView>

    /** Creates the server when [id] is null. A null credential keeps the stored one, an empty credential removes it. */
    suspend fun saveMcpServer(by: Principal, id: String?, input: McpServerInput): McpServerView

    suspend fun deleteMcpServer(by: Principal, id: String)
}
