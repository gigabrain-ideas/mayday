package mayday.shared.domain.secondary

import mayday.agents.domain.secondary.LlmConfigRepository
import mayday.agents.domain.secondary.McpServerRepository
import mayday.shared.domain.secondary.Store

/** The [Store] of the domains plus the settings of the infrastructure adapters: the LLM gateway and the MCP servers. */
interface AdapterStore : Store {
    val mcpServers: McpServerRepository
    val config: LlmConfigRepository
}
