package mayday

import kotlinx.coroutines.runBlocking
import mayday.adapters.memory.InProcessEventBus
import mayday.adapters.memory.MemoryStore
import mayday.adapters.postgres.PostgresStore
import mayday.agents.AgentDispatcher
import mayday.agents.AgentRepository
import mayday.agents.AgentService
import mayday.agents.ConfigRepository
import mayday.agents.CredentialProviderFactory
import mayday.agents.LlmProviderFactory
import mayday.agents.McpServerRepository
import mayday.agents.RemoteToolsFactory
import mayday.agents.RunRepository
import mayday.agents.ToolCatalog
import mayday.alerting.AlertRepository
import mayday.alerting.AlertService
import mayday.audit.ports.primary.AuditTrail
import mayday.audit.ports.secondary.AuditSink
import mayday.directory.domain.logic.DirectoryService
import mayday.directory.ports.primary.Directory
import mayday.directory.ports.secondary.ProjectRepository
import mayday.directory.ports.secondary.TeamRepository
import mayday.escalation.EscalationPolicyRepository
import mayday.escalation.EscalationRepository
import mayday.escalation.EscalationService
import mayday.escalation.Pager
import mayday.identity.IdentityService
import mayday.identity.TokenRepository
import mayday.identity.UserRepository
import mayday.incidents.IncidentRepository
import mayday.incidents.IncidentService
import mayday.incidents.TimelineRepository
import mayday.oncall.OnCallService
import mayday.oncall.OverrideRepository
import mayday.oncall.ScheduleRepository
import mayday.policy.domain.logic.PolicyService
import mayday.policy.ports.secondary.ChangeRequestRepository
import mayday.policy.ports.secondary.SettingRepository
import mayday.provisioning.GroupRepository
import mayday.provisioning.GroupSync
import mayday.provisioning.ProvisioningService
import mayday.reporting.ReportService
import mayday.runbooks.RunbookRepository
import mayday.runbooks.RunbookService
import mayday.shared.domain.logic.SecretBox
import mayday.shared.domain.logic.TokenSigner
import mayday.shared.domain.logic.TracedEventBus
import mayday.shared.ports.secondary.EventBus
import mayday.shared.ports.secondary.Telemetry
import mayday.tools.MaydayTools
import org.springframework.beans.factory.getBean
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import java.time.Clock

/** The repositories of one store and the outbound adapters, for tests that wire the domain without the web server. */
class Ports(
    val projects: ProjectRepository,
    val teams: TeamRepository,
    val users: UserRepository,
    val tokens: TokenRepository,
    val settings: SettingRepository,
    val changeRequests: ChangeRequestRepository,
    val incidents: IncidentRepository,
    val timeline: TimelineRepository,
    val alerts: AlertRepository,
    val agents: AgentRepository,
    val runs: RunRepository,
    val mcpServers: McpServerRepository,
    val config: ConfigRepository,
    val schedules: ScheduleRepository,
    val overrides: OverrideRepository,
    val escalationPolicies: EscalationPolicyRepository,
    val escalations: EscalationRepository,
    val groups: GroupRepository,
    val runbooks: RunbookRepository,
    val events: EventBus,
    val llm: LlmProviderFactory = LlmProviderFactory.none,
    val dispatcher: AgentDispatcher = AgentDispatcher.none,
    val clock: Clock = Clock.systemUTC(),
    val close: () -> Unit = {},
    val credentials: CredentialProviderFactory = CredentialProviderFactory.none,
    val telemetry: Telemetry = Telemetry.noop,
    val audit: List<AuditSink> = emptyList(),
    val pager: Pager = Pager.none,
    val remoteTools: RemoteToolsFactory = RemoteToolsFactory.none,
) {
    fun with(
        telemetry: Telemetry = this.telemetry,
        llm: LlmProviderFactory = this.llm,
        dispatcher: AgentDispatcher = this.dispatcher,
        credentials: CredentialProviderFactory = this.credentials,
        audit: List<AuditSink> = this.audit,
        clock: Clock = this.clock,
        pager: Pager = this.pager,
        remoteTools: RemoteToolsFactory = this.remoteTools,
    ) = Ports(
        projects, teams, users, tokens, settings, changeRequests, incidents, timeline, alerts, agents, runs, mcpServers, config,
        schedules, overrides, escalationPolicies, escalations, groups, runbooks, events, llm, dispatcher, clock, close, credentials, telemetry, audit, pager, remoteTools,
    )
}

fun MemoryStore.ports(events: EventBus = InProcessEventBus()) = Ports(
    projects, teams, users, tokens, settings, changeRequests, incidents, timeline, alerts, agents, runs, mcpServers, config,
    schedules, overrides, escalationPolicies, escalations, groups, runbooks, events, close = { close() },
)

fun PostgresStore.ports(events: EventBus) = Ports(
    projects, teams, users, tokens, settings, changeRequests, incidents, timeline, alerts, agents, runs, mcpServers, config,
    schedules, overrides, escalationPolicies, escalations, groups, runbooks, events,
    close = { (events as? AutoCloseable)?.close(); close() },
)

/** The domain services over [ports], wired by the same Spring beans as the server. */
class TestApp(val settings: AppSettings, val ports: Ports, audit: AuditTrail = AuditTrail.none) : AutoCloseable {
    val context = AnnotationConfigApplicationContext().apply {
        registerBean(AppSettings::class.java, { settings })
        registerBean(Clock::class.java, { ports.clock })
        registerBean(Telemetry::class.java, { ports.telemetry })
        registerBean(EventBus::class.java, { TracedEventBus(ports.events, ports.telemetry) })
        registerBean(LlmProviderFactory::class.java, { ports.llm })
        registerBean(AgentDispatcher::class.java, { ports.dispatcher })
        registerBean(CredentialProviderFactory::class.java, { ports.credentials })
        registerBean(Pager::class.java, { ports.pager })
        registerBean(RemoteToolsFactory::class.java, { ports.remoteTools })
        registerBean(AuditTrail::class.java, { audit })
        registerBean("projectRepository", ProjectRepository::class.java, { ports.projects })
        registerBean("teamRepository", TeamRepository::class.java, { ports.teams })
        registerBean("userRepository", UserRepository::class.java, { ports.users })
        registerBean("tokenRepository", TokenRepository::class.java, { ports.tokens })
        registerBean("settingRepository", SettingRepository::class.java, { ports.settings })
        registerBean("changeRequestRepository", ChangeRequestRepository::class.java, { ports.changeRequests })
        registerBean("incidentRepository", IncidentRepository::class.java, { ports.incidents })
        registerBean("timelineRepository", TimelineRepository::class.java, { ports.timeline })
        registerBean("alertRepository", AlertRepository::class.java, { ports.alerts })
        registerBean("agentRepository", AgentRepository::class.java, { ports.agents })
        registerBean("runRepository", RunRepository::class.java, { ports.runs })
        registerBean("mcpServerRepository", McpServerRepository::class.java, { ports.mcpServers })
        registerBean("configRepository", ConfigRepository::class.java, { ports.config })
        registerBean("scheduleRepository", ScheduleRepository::class.java, { ports.schedules })
        registerBean("overrideRepository", OverrideRepository::class.java, { ports.overrides })
        registerBean("escalationPolicyRepository", EscalationPolicyRepository::class.java, { ports.escalationPolicies })
        registerBean("escalationRepository", EscalationRepository::class.java, { ports.escalations })
        registerBean("groupRepository", GroupRepository::class.java, { ports.groups })
        registerBean("runbookRepository", RunbookRepository::class.java, { ports.runbooks })
        register(
            DomainConfiguration::class.java, DirectoryService::class.java, PolicyService::class.java, IdentityService::class.java,
            IncidentService::class.java, AlertService::class.java, RunbookService::class.java, AgentService::class.java,
            ReportService::class.java, OnCallService::class.java, EscalationService::class.java, GroupSync::class.java,
            ProvisioningService::class.java, MaydayTools::class.java,
        )
        refresh()
    }

    val directory: Directory get() = context.getBean()
    val policy: PolicyService get() = context.getBean()
    val identity: IdentityService get() = context.getBean()
    val incidents: IncidentService get() = context.getBean()
    val alerts: AlertService get() = context.getBean()
    val runbooks: RunbookService get() = context.getBean()
    val agents: AgentService get() = context.getBean()
    val reports: ReportService get() = context.getBean()
    val onCall: OnCallService get() = context.getBean()
    val escalation: EscalationService get() = context.getBean()
    val groupSync: GroupSync get() = context.getBean()
    val provisioning: ProvisioningService get() = context.getBean()
    val maydayTools: MaydayTools get() = context.getBean()
    val tools: ToolCatalog get() = context.getBean()
    val signer: TokenSigner get() = context.getBean()
    val box: SecretBox get() = context.getBean()

    /** What the server's startup runner does first. */
    suspend fun start() = agents.ensureInternalAgent()

    fun stop() = close()

    override fun close() {
        context.close()
        ports.close()
    }

    companion object {
        fun started(settings: AppSettings, ports: Ports, audit: AuditTrail = AuditTrail.none) = TestApp(settings, ports, audit).also { runBlocking { it.start() } }
    }
}
