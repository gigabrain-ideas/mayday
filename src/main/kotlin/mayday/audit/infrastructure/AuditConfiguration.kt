package mayday.audit.infrastructure

import mayday.AppSettings
import mayday.MaydayProperties
import mayday.VERSION
import mayday.audit.domain.secondary.AuditSink
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.infrastructure.credentials.CredentialProviderFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/** The audit log writes to the sinks that MAYDAY_AUDIT_SINKS selects and to every [AuditSink] bean. */
@Configuration(proxyBeanMethods = false)
class AuditConfiguration {
    @Bean(destroyMethod = "close")
    fun auditLog(
        props: MaydayProperties,
        settings: AppSettings,
        credentials: CredentialProviderFactory,
        clock: Clock,
        telemetry: Telemetry,
        sinks: ObjectProvider<AuditSink>,
    ) = AuditLog(
        props.audit.sinkConfig().build(credentials) + sinks.orderedStream().toList(),
        settings.audit,
        AuditChain.key(settings.signingKey(), settings.auditKey),
        clock,
        telemetry::currentTraceId,
        mapOf("version" to VERSION),
    )
}
