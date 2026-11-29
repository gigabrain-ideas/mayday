package mayday

import mayday.adapters.grpc.CallThreads
import mayday.adapters.grpc.GrpcPort
import mayday.agents.RecordingDispatcher
import mayday.agents.ScriptedLlm
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary

@TestConfiguration(proxyBeanMethods = false)
class TestServerConfig {
    @Bean @org.springframework.grpc.server.GlobalServerInterceptor fun callThreads() = CallThreads()
    @Bean @Primary fun fakeLlm() = ScriptedLlm()
    @Bean @Primary fun recordingDispatcher() = RecordingDispatcher()
    @Bean fun grpcPort() = GrpcPort()
    @Bean fun auditSink() = mayday.audit.ports.secondary.RecordingSink()
    @Bean @Primary fun recordingPager() = mayday.escalation.RecordingPager()

    @Bean(destroyMethod = "close")
    @Primary
    fun recordingAuditLog(sink: mayday.audit.ports.secondary.RecordingSink, settings: mayday.AppSettings, clock: java.time.Clock, telemetry: mayday.shared.ports.secondary.Telemetry) = mayday.adapters.audit.AuditLog(
        listOf(sink), settings.audit, mayday.audit.domain.logic.AuditChain.key(settings.signingKey(), settings.auditKey), clock, telemetry::currentTraceId,
    )
}
