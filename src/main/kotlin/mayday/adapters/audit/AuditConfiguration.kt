package mayday.adapters.audit

import mayday.AppSettings
import mayday.Ports
import mayday.VERSION
import mayday.audit.domain.logic.AuditChain
import mayday.shared.ports.secondary.Telemetry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration(proxyBeanMethods = false)
class AuditConfiguration {
    @Bean(destroyMethod = "close")
    fun auditLog(settings: AppSettings, ports: Ports, clock: Clock, telemetry: Telemetry) = AuditLog(
        ports.audit, settings.audit, AuditChain.key(settings.signingKey(), settings.auditKey), clock,
        telemetry::currentTraceId, mapOf("version" to VERSION),
    )
}
