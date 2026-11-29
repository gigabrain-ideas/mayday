package mayday.infrastructure.inmemory

import java.util.concurrent.CopyOnWriteArrayList
import mayday.agents.GatewayAuth
import mayday.agents.McpServerRepository
import mayday.agents.RemoteToolsFactory
import mayday.agents.ToolCatalog
import mayday.shared.domain.logic.SecretBox
import mayday.tools.CompositeCatalog
import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Primary

/** Tools that a test adds to the agent catalog, in place of the remote MCP servers. */
@TestComponent
@Primary
class ExtraTools : CopyOnWriteArrayList<ToolCatalog>(), RemoteToolsFactory {
    override fun create(servers: McpServerRepository, box: SecretBox, identity: suspend () -> GatewayAuth): ToolCatalog = CompositeCatalog(this)
}
