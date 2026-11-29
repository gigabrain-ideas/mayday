package mayday

import mayday.agents.AgentService
import mayday.agents.McpServerRepository
import mayday.agents.RemoteToolsFactory
import mayday.agents.ToolCatalog
import mayday.audit.ports.primary.AuditTrail
import mayday.provisioning.GroupSyncSettings
import mayday.shared.domain.logic.SecretBox
import mayday.shared.domain.logic.TokenSigner
import mayday.tools.AuditedCatalog
import mayday.tools.CompositeCatalog
import mayday.tools.MaydayTools
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Lazy

/** Domain values and the agent tool catalog that the services get injected. The services themselves are @Service beans. */
@Configuration(proxyBeanMethods = false)
class DomainConfiguration {
    @Bean
    fun tokenSigner(settings: AppSettings) = TokenSigner(settings.signingKey().toByteArray())

    @Bean
    fun secretBox(settings: AppSettings) = SecretBox(settings.signingKey().toByteArray())

    @Bean
    fun groupSyncSettings(settings: AppSettings): GroupSyncSettings = settings.groups

    /** The tools that agents call: the Mayday tools and the tools of the remote MCP servers, audited. */
    @Bean
    fun agentTools(tools: MaydayTools, remote: RemoteToolsFactory, servers: McpServerRepository, box: SecretBox, @Lazy agents: AgentService, audit: AuditTrail): ToolCatalog =
        AuditedCatalog(CompositeCatalog(listOf(tools, remote.create(servers, box) { agents.gatewayAuth() })), audit)
}
