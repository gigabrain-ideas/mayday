package mayday

import java.time.Clock
import mayday.adapters.audit.AuditLog
import mayday.adapters.credentials.Credentials
import mayday.adapters.memory.MemoryConfiguration
import mayday.agents.AgentService
import mayday.agents.LlmEnvironment
import mayday.agents.RecordingDispatcher
import mayday.agents.RemoteToolsFactory
import mayday.agents.ScriptedLlm
import mayday.alerting.AlertService
import mayday.audit.domain.logic.AuditChain
import mayday.audit.domain.model.AuditSettings
import mayday.audit.ports.secondary.RecordingSink
import mayday.directory.domain.logic.DirectoryService
import mayday.escalation.EscalationService
import mayday.escalation.RecordingPager
import mayday.identity.IdentityService
import mayday.incidents.IncidentService
import mayday.oncall.OnCallService
import mayday.policy.domain.logic.PolicyService
import mayday.provisioning.GroupSync
import mayday.provisioning.ProvisioningService
import mayday.reporting.ReportService
import mayday.runbooks.RunbookService
import mayday.shared.ports.secondary.Telemetry
import mayday.tools.CompositeCatalog
import mayday.tools.MaydayTools
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import

@TestConfiguration(proxyBeanMethods = false)
@EnableConfigurationProperties(MaydayProperties::class)
@Import(
    MemoryConfiguration::class, DomainConfiguration::class, DirectoryService::class, PolicyService::class, IdentityService::class,
    IncidentService::class, AlertService::class, RunbookService::class, AgentService::class, ReportService::class, OnCallService::class,
    EscalationService::class, GroupSync::class, ProvisioningService::class, MaydayTools::class, Fixture::class,
)
class ComponentTestConfig {
    @Bean fun llmEnvironment() = LlmEnvironment()
    @Bean fun appSettings(llm: LlmEnvironment) = AppSettings(secretKey = "test-secret", publicUrl = "http://mayday.test", llm = llm)
    @Bean fun clock() = TestClock()
    @Bean fun telemetry(): Telemetry = Telemetry.noop
    @Bean fun credentials() = Credentials()
    @Bean fun fakeLlm() = ScriptedLlm()
    @Bean fun recordingDispatcher() = RecordingDispatcher()
    @Bean fun recordingPager() = RecordingPager()
    @Bean fun recordingSink() = RecordingSink()
    @Bean fun extraTools() = ExtraTools()
    @Bean fun remoteTools(extra: ExtraTools) = RemoteToolsFactory { _, _, _ -> CompositeCatalog(extra) }
    @Bean fun auditLog(sink: RecordingSink, clock: Clock) = AuditLog(listOf(sink), AuditSettings(), AuditChain.key("test-secret"), clock)
}
