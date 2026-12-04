package mayday.shared.application.mcp

import mayday.VERSION
import mayday.agents.domain.services.AuditedTools
import mayday.audit.domain.primary.AuditTrail
import mayday.shared.domain.secondary.Telemetry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** The MCP server that exposes the Mayday tools to external agents. */
@Configuration(proxyBeanMethods = false)
class McpConfiguration {
    @Bean
    fun mcpServer(
        tools: MaydayTools,
        telemetry: Telemetry,
        audit: AuditTrail,
    ) = McpServer(AuditedTools(tools, audit), VERSION, telemetry, audit)
}
