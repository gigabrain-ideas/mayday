package mayday.agents.domain.primary

import mayday.agents.domain.model.McpServerConfig

/** The connections to the remote MCP servers, for the infrastructure that calls them. */
interface McpConnections {
    /** The servers whose tools the caller gets: each enabled server for the built-in agent ([internal]), none for an external agent. */
    suspend fun connections(internal: Boolean): List<McpServerConfig>

    /** The stored credential of the server. Empty when it has none. */
    fun credential(server: McpServerConfig): String
}
