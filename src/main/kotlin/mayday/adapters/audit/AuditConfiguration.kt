package mayday.adapters.audit

import mayday.AppSettings
import mayday.MaydayProperties
import mayday.VERSION
import mayday.agents.CredentialProviderFactory
import mayday.audit.domain.logic.AuditChain
import mayday.shared.ports.secondary.Telemetry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration(proxyBeanMethods = false)
class AuditConfiguration {
    @Bean(destroyMethod = "close")
    fun auditLog(props: MaydayProperties, settings: AppSettings, credentials: CredentialProviderFactory, clock: Clock, telemetry: Telemetry) = AuditLog(
        props.audit.sinkConfig().build(credentials), settings.audit, AuditChain.key(settings.signingKey(), settings.auditKey), clock,
        telemetry::currentTraceId, mapOf("version" to VERSION),
    )
}
