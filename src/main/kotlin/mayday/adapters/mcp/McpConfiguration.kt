package mayday.adapters.mcp

import mayday.VERSION
import mayday.agents.domain.logic.AuditedTools
import mayday.audit.ports.primary.AuditTrail
import mayday.infrastructure.tools.MaydayTools
import mayday.shared.ports.secondary.Telemetry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** The MCP server that exposes the Mayday tools to external agents. */
@Configuration(proxyBeanMethods = false)
class McpConfiguration {
    @Bean
    fun mcpServer(tools: MaydayTools, telemetry: Telemetry, audit: AuditTrail) = McpServer(AuditedTools(tools, audit), VERSION, telemetry, audit)
}
