package mayday

import kotlinx.coroutines.runBlocking
import mayday.audit.ports.primary.AuditTrail
import mayday.directory.ports.primary.Directory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class DomainConfiguration {
    @Bean(destroyMethod = "stop")
    fun app(settings: AppSettings, ports: Ports, directory: Directory, audit: AuditTrail): App =
        App(settings, ports, directory, audit).also { runBlocking { it.start() } }
}
