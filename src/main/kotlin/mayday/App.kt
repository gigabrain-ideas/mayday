package mayday

import mayday.agents.AgentDispatcher
import mayday.agents.AgentRepository
import mayday.agents.AgentService
import mayday.agents.ConfigRepository
import mayday.agents.CredentialProviderFactory
import mayday.agents.LlmEnvironment
import mayday.agents.LlmProviderFactory
import mayday.agents.McpServerRepository
import mayday.agents.RemoteToolsFactory
import mayday.agents.RunRepository
import mayday.alerting.AlertRepository
import mayday.alerting.AlertService
import mayday.directory.DirectoryService
import mayday.directory.ProjectRepository
import mayday.directory.TeamRepository
import mayday.identity.IdentityService
import mayday.identity.TokenRepository
import mayday.identity.UserRepository
import mayday.incidents.IncidentRepository
import mayday.incidents.IncidentService
import mayday.incidents.TimelineRepository
import mayday.policy.ChangeRequestRepository
import mayday.policy.PolicyService
import mayday.policy.SettingRepository
import mayday.oncall.OnCallService
import mayday.oncall.OverrideRepository
import mayday.oncall.ScheduleRepository
import mayday.escalation.EscalationPolicyRepository
import mayday.escalation.EscalationRepository
import mayday.escalation.EscalationService
import mayday.escalation.Pager
import mayday.provisioning.GroupRepository
import mayday.provisioning.GroupSync
import mayday.provisioning.GroupSyncSettings
import mayday.provisioning.ProvisioningService
import mayday.reporting.ReportService
import mayday.runbooks.RunbookRepository
import mayday.runbooks.RunbookService
import java.time.Clock
import mayday.shared.ports.secondary.EventBus
import mayday.adapters.memory.InProcessEventBus
import mayday.shared.domain.logic.SecretBox
import mayday.shared.ports.secondary.Telemetry
import mayday.shared.domain.logic.TracedEventBus
import mayday.shared.domain.logic.TokenSigner
import mayday.agents.ToolCatalog
import mayday.audit.AuditChain
import mayday.audit.AuditLog
import mayday.audit.AuditSettings
import mayday.audit.AuditSink
import mayday.tools.AuditedCatalog
import mayday.tools.CompositeCatalog
import mayday.tools.MaydayTools

const val VERSION = "0.1.0"

/** Settings that the bounded contexts need. The Spring adapter fills them from the environment. */
data class AppSettings(
    val publicUrl: String = "http://localhost:8080",
    val secretKey: String = "",
    val adminEmails: Set<String> = emptySet(),
    val llm: LlmEnvironment = LlmEnvironment(),
    val agentConcurrency: Int = 16,
    val groups: GroupSyncSettings = GroupSyncSettings(),
    val audit: AuditSettings = AuditSettings(),
    /** MAYDAY_AUDIT_KEY. Empty: derived from [secretKey]. */
    val auditKey: String = "",
)

/** The storage adapter's ports: repositories and the event bus. Configuration selects the adapter. */
class Storage(val ports: Ports)

/** Every outbound port the application needs. Adapters provide one implementation each. */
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

/** Composition of the bounded contexts on top of the ports. It has no framework code. */
class App(val settings: AppSettings, val ports: Ports) {
    /** Every authenticated call reads its user and token: one shared cache, so a write anywhere in this replica clears it. */
    private val users = mayday.identity.CachedUsers(ports.users, ports.clock)
    private val tokens = mayday.identity.CachedTokens(ports.tokens, ports.clock)
    /** The lists every open tab reloads: one shared first page per filter (see docs/domains/web.md, Load). */
    private val alertStore = mayday.alerting.CachedAlerts(ports.alerts, ports.events, ports.clock)
    private val incidentStore = mayday.incidents.CachedIncidents(ports.incidents, ports.events, ports.clock)
    private val key = settings.secretKey.ifEmpty { "insecure-development-key-change-me" }.toByteArray()
    val signer = TokenSigner(key)
    val audit = AuditLog(
        ports.audit, settings.audit, AuditChain.key(String(key), settings.auditKey), ports.clock,
        { ports.telemetry.currentTraceId() }, mapOf("version" to VERSION),
    )
    val box = SecretBox(key)
    val directory = DirectoryService(ports.projects, ports.teams, ports.clock)
    private val events: EventBus = TracedEventBus(ports.events, ports.telemetry)
    val policy = PolicyService(ports.settings, ports.changeRequests, directory, events, ports.clock, audit)
    val incidents = IncidentService(incidentStore, ports.timeline, directory, policy, events, ports.clock, ports.telemetry)
    val alerts = AlertService(alertStore, incidents, directory, policy, events, ports.clock, ports.telemetry)
    val runbooks = RunbookService(ports.runbooks, directory, events, ports.clock, audit)
    lateinit var identity: IdentityService
    lateinit var tools: ToolCatalog
    val agents: AgentService = AgentService(
        ports.agents, ports.runs, ports.mcpServers, ports.config, incidents, alerts, { identity }, policy, box,
        ports.llm, ports.dispatcher, { tools }, events, ports.clock, settings.publicUrl, settings.llm, settings.agentConcurrency,
        ports.credentials, ports.telemetry, audit = audit, runbooks = runbooks,
    )
    val reports = ReportService(incidentStore, alertStore, directory)
    val onCall = OnCallService(ports.schedules, ports.overrides, users, directory, events, ports.clock)
    val escalation = EscalationService(
        ports.escalationPolicies, ports.escalations, alertStore, onCall, users, directory, policy, events, ports.clock,
        settings.publicUrl, ports.pager,
    )
    val groupSync = GroupSync(users, directory, settings.groups, audit) { onCall }
    val provisioning = ProvisioningService(users, ports.groups, directory, groupSync, ports.clock, settings.adminEmails)
    val maydayTools: MaydayTools

    init {
        identity = IdentityService(users, tokens, ports.teams, agents, signer, ports.clock, settings.adminEmails, policy, audit)
        identity.membership = onCall
        identity.groupSync = groupSync
        maydayTools = MaydayTools(incidents, alerts, directory, policy, { identity }, { agents }, onCall, runbooks)
        tools = AuditedCatalog(CompositeCatalog(listOf(maydayTools, ports.remoteTools.create(ports.mcpServers, box) { agents.gatewayAuth() })), audit)
        alerts.automation = agents
        alerts.lifecycle = escalation
        alerts.coverage = agents
        incidents.alerts = alerts
        policy.listener = identity
        ports.events.subscribe { if (it.type == "setting.changed" || it.type == EventBus.RESYNC) policy.invalidate() }
    }

    suspend fun start() = agents.ensureInternalAgent()

    fun stop() {
        agents.shutdown()
        audit.close()
        ports.close()
    }
}
