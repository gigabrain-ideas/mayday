package mayday.infrastructure.storage

import mayday.infrastructure.llm.LlmConfigRepository
import mayday.infrastructure.mcp.McpServerRepository
import mayday.shared.ports.secondary.Store

/** The [Store] of the domains plus the settings of the infrastructure adapters: the LLM gateway and the MCP servers. */
interface AdapterStore : Store {
    val mcpServers: McpServerRepository
    val config: LlmConfigRepository
}
