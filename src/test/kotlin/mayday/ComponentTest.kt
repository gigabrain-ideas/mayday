package mayday

import kotlinx.coroutines.runBlocking
import mayday.adapters.audit.AuditLog
import mayday.adapters.credentials.Credentials
import mayday.adapters.memory.MemoryConfiguration
import mayday.adapters.memory.MemoryStore
import mayday.agents.AgentRun
import mayday.agents.AgentService
import mayday.agents.LlmEnvironment
import mayday.agents.LlmInput
import mayday.agents.RemoteToolsFactory
import mayday.agents.RunRepository
import mayday.agents.ToolCatalog
import mayday.alerting.AlertService
import mayday.audit.domain.logic.AuditChain
import mayday.audit.domain.model.AuditSettings
import mayday.directory.domain.logic.DirectoryService
import mayday.directory.ports.primary.Directory
import mayday.escalation.EscalationService
import mayday.identity.IdentityService
import mayday.identity.OrgRole
import mayday.identity.Principal
import mayday.identity.TeamRole
import mayday.identity.User
import mayday.identity.UserRepository
import mayday.incidents.IncidentService
import mayday.oncall.OnCallService
import mayday.policy.domain.logic.PolicyService
import mayday.provisioning.GroupSync
import mayday.provisioning.ProvisioningService
import mayday.reporting.ReportService
import mayday.runbooks.RunbookService
import mayday.shared.domain.model.Ids
import mayday.shared.ports.secondary.EventBus
import mayday.shared.ports.secondary.Telemetry
import mayday.tools.CompositeCatalog
import mayday.tools.MaydayTools
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.stereotype.Component
import org.springframework.test.annotation.DirtiesContext
import java.time.Clock
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** A test of the domain services as Spring wires them, over the memory store and recording adapters. Each test gets a fresh context. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@SpringBootTest(classes = [ComponentTestConfig::class], webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = ["mayday.data-dir=none"])
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
annotation class ComponentTest

/** Tools that a test adds to the agent catalog, as the remote MCP servers would. */
class ExtraTools : CopyOnWriteArrayList<ToolCatalog>()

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
    @Bean fun clock(): Clock = Clock.systemUTC()
    @Bean fun telemetry(): Telemetry = Telemetry.noop
    @Bean fun credentials() = Credentials()
    @Bean fun fakeLlm() = FakeLlm()
    @Bean fun recordingDispatcher() = RecordingDispatcher()
    @Bean fun recordingPager() = RecordingPager()
    @Bean fun recordingSink() = RecordingSink()
    @Bean fun extraTools() = ExtraTools()
    @Bean fun remoteTools(extra: ExtraTools) = RemoteToolsFactory { _, _, _ -> CompositeCatalog(extra) }
    @Bean fun auditLog(sink: RecordingSink, clock: Clock) = AuditLog(listOf(sink), AuditSettings(), AuditChain.key("test-secret"), clock)
}

/** Makes the clock of a [ComponentTest] move only by hand. */
@TestConfiguration(proxyBeanMethods = false)
class TestClockConfig {
    @Bean @Primary fun testClock() = TestClock()
}

/** The seed data of a [ComponentTest]: one project, two teams, four users, and the recording adapters. */
@Component
class Fixture(
    val store: MemoryStore,
    val directory: Directory,
    val users: UserRepository,
    val runs: RunRepository,
    val identity: IdentityService,
    val agents: AgentService,
    val policy: PolicyService,
    val events: EventBus,
    val clock: Clock,
    val llm: FakeLlm,
    val dispatcher: RecordingDispatcher,
    val pager: RecordingPager,
    val auditSink: RecordingSink,
    val extraTools: ExtraTools,
) {
    val project = runBlocking { agents.ensureInternalAgent(); directory.createProject("Payments", "payments") }
    val team = runBlocking { directory.createTeam("Checkout", "checkout", project.id) }
    val other = runBlocking { directory.createTeam("SRE", "sre", null) }

    private fun user(email: String, role: OrgRole, teams: Map<String, TeamRole> = emptyMap()) =
        User(Ids.new(), email, email.substringBefore('@'), role, teams, emptySet(), createdAt = Instant.now()).also { runBlocking { users.save(it) } }

    val adminUser = user("admin@example.com", OrgRole.ADMIN)
    val teamAdminUser = user("lead@example.com", OrgRole.MEMBER, mapOf(team.id to TeamRole.ADMIN))
    val memberUser = user("member@example.com", OrgRole.MEMBER, mapOf(team.id to TeamRole.MEMBER))
    val viewerUser = user("viewer@example.com", OrgRole.VIEWER)

    val admin: Principal get() = identity.principalForUser(adminUser)
    val lead: Principal get() = identity.principalForUser(teamAdminUser)
    val member: Principal get() = identity.principalForUser(memberUser)
    val viewer: Principal get() = identity.principalForUser(viewerUser)

    suspend fun enableLlm() = agents.updateLlm(admin, LlmInput(apiKey = "sk-test", enabled = true))

    suspend fun awaitRun(id: String, timeoutMs: Long = 5000): AgentRun {
        eventually(timeoutMs, "run $id did not finish") { runs.get(id)!!.status.terminal }
        return runs.get(id)!!
    }
}
