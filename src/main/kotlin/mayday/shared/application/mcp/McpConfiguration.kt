package mayday.shared.application.mcp

import mayday.VERSION
import mayday.agents.domain.primary.ToolCalls
import mayday.shared.domain.secondary.Telemetry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** The MCP server that exposes the Mayday tools to external agents. */
@Configuration(proxyBeanMethods = false)
class McpConfiguration {
    @Bean
    fun mcpServer(
        tools: ToolCalls,
        telemetry: Telemetry,
    ) = McpServer(tools, VERSION, telemetry)
}
