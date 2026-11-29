package mayday

import mayday.agents.AgentService
import mayday.agents.McpServerRepository
import mayday.agents.RemoteToolsFactory
import mayday.agents.ToolCatalog
import mayday.alerting.AlertRepository
import mayday.alerting.CachedAlerts
import mayday.audit.ports.primary.AuditTrail
import mayday.identity.CachedTokens
import mayday.identity.CachedUsers
import mayday.identity.TokenRepository
import mayday.identity.UserRepository
import mayday.incidents.CachedIncidents
import mayday.incidents.IncidentRepository
import mayday.provisioning.GroupSyncSettings
import mayday.shared.domain.logic.SecretBox
import mayday.shared.domain.logic.TokenSigner
import mayday.shared.ports.secondary.EventBus
import mayday.tools.AuditedCatalog
import mayday.tools.CompositeCatalog
import mayday.tools.MaydayTools
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Lazy
import org.springframework.context.annotation.Primary
import java.time.Clock

/** Domain values and decorators that the services get injected. The services themselves are @Service beans. */
@Configuration(proxyBeanMethods = false)
class DomainConfiguration {
    @Bean
    fun tokenSigner(settings: AppSettings) = TokenSigner(settings.signingKey().toByteArray())

    @Bean
    fun secretBox(settings: AppSettings) = SecretBox(settings.signingKey().toByteArray())

    @Bean
    fun groupSyncSettings(settings: AppSettings): GroupSyncSettings = settings.groups

    /** Every authenticated call reads its user and token: one shared cache, so a write anywhere in this replica clears it. */
    @Bean
    @Primary
    fun cachedUsers(@Qualifier("userRepository") store: UserRepository, clock: Clock): UserRepository = CachedUsers(store, clock)

    @Bean
    @Primary
    fun cachedTokens(@Qualifier("tokenRepository") store: TokenRepository, clock: Clock): TokenRepository = CachedTokens(store, clock)

    /** The lists every open tab reloads: one shared first page per filter. */
    @Bean
    @Primary
    fun cachedAlerts(@Qualifier("alertRepository") store: AlertRepository, events: EventBus, clock: Clock): AlertRepository = CachedAlerts(store, events, clock)

    @Bean
    @Primary
    fun cachedIncidents(@Qualifier("incidentRepository") store: IncidentRepository, events: EventBus, clock: Clock): IncidentRepository =
        CachedIncidents(store, events, clock)

    /** The tools that agents call: the Mayday tools and the tools of the remote MCP servers, audited. */
    @Bean
    @Primary
    fun agentTools(tools: MaydayTools, remote: RemoteToolsFactory, servers: McpServerRepository, box: SecretBox, @Lazy agents: AgentService, audit: AuditTrail): ToolCatalog =
        AuditedCatalog(CompositeCatalog(listOf(tools, remote.create(servers, box) { agents.gatewayAuth() })), audit)
}
