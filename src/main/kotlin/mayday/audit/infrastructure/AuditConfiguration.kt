package mayday.audit.infrastructure

import mayday.AppSettings
import mayday.MaydayProperties
import mayday.VERSION
import mayday.audit.domain.primary.AuditVerification
import mayday.audit.domain.secondary.AuditDelivery
import mayday.audit.domain.secondary.AuditRecordCodec
import mayday.audit.domain.secondary.AuditSink
import mayday.audit.domain.services.AuditLog
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.infrastructure.credentials.CredentialProviderFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.task.SimpleAsyncTaskExecutor
import org.springframework.core.task.TaskExecutor
import java.time.Clock

/** Executor of the audit writer and of one worker for each sink. */
const val AUDIT_EXECUTOR = "auditExecutor"

/** The audit log writes to the sinks that MAYDAY_AUDIT_SINKS selects and to every [AuditSink] bean. */
@Configuration(proxyBeanMethods = false)
class AuditConfiguration {
    @Bean(AUDIT_EXECUTOR)
    fun auditExecutor() = SimpleAsyncTaskExecutor("mayday-audit-").apply { isDaemon = true }

    @Bean(destroyMethod = "close")
    fun auditDelivery(
        props: MaydayProperties,
        settings: AppSettings,
        credentials: CredentialProviderFactory,
        sinks: ObjectProvider<AuditSink>,
        @Qualifier(AUDIT_EXECUTOR) executor: TaskExecutor,
    ) = BufferedAuditDelivery(
        props.audit.sinkConfig().build(credentials) + sinks.orderedStream().toList(),
        settings.audit.sinkBuffer,
        executor,
    )

    @Bean(destroyMethod = "close")
    fun auditLog(
        settings: AppSettings,
        delivery: AuditDelivery,
        codec: AuditRecordCodec,
        verification: AuditVerification,
        clock: Clock,
        telemetry: Telemetry,
        @Qualifier(AUDIT_EXECUTOR) executor: TaskExecutor,
    ) = AuditLog(
        delivery,
        settings.audit,
        verification.key(settings.signingKey(), settings.auditKey),
        codec,
        executor,
        clock,
        telemetry::currentTraceId,
        mapOf("version" to VERSION),
    )
}
