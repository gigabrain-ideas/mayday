package mayday

import kotlinx.coroutines.runBlocking
import mayday.audit.ports.primary.AuditTrail
import mayday.directory.ports.primary.Directory
import mayday.identity.IdentityService
import mayday.policy.ports.primary.Policy
import mayday.shared.domain.logic.TracedEventBus
import mayday.shared.ports.secondary.EventBus
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class DomainConfiguration {
    @Bean
    fun eventBus(ports: Ports): EventBus = TracedEventBus(ports.events, ports.telemetry)

    @Bean(destroyMethod = "stop")
    fun app(settings: AppSettings, ports: Ports, directory: Directory, audit: AuditTrail, policy: Policy): App =
        App(settings, ports, directory, audit, policy).also { runBlocking { it.start() } }

    @Bean
    fun identityService(app: App): IdentityService = app.identity
}
