package mayday.adapters.mcp

import mayday.VERSION
import mayday.agents.RemoteToolsFactory
import mayday.shared.ports.secondary.Telemetry
import mayday.tools.AuditedCatalog
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** The MCP adapters: the server that exposes the Mayday tools, and the gateway to the tools of remote MCP servers. */
@Configuration(proxyBeanMethods = false)
class McpConfiguration {
    @Bean
    fun remoteTools(telemetry: Telemetry) = RemoteToolsFactory { servers, box, identity -> McpGateway(servers, box, identity, telemetry) }

    @Bean
    fun mcpServer(tools: mayday.tools.MaydayTools, telemetry: Telemetry, audit: mayday.audit.ports.primary.AuditTrail) = McpServer(AuditedCatalog(tools, audit), VERSION, telemetry, audit)
}
