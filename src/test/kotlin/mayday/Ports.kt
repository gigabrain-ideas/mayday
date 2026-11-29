package mayday

import java.time.Clock
import mayday.adapters.memory.InProcessEventBus
import mayday.adapters.memory.MemoryStore
import mayday.adapters.postgres.PostgresStore
import mayday.agents.AgentDispatcher
import mayday.agents.AgentRepository
import mayday.agents.ConfigRepository
import mayday.agents.CredentialProviderFactory
import mayday.agents.LlmProviderFactory
import mayday.agents.McpServerRepository
import mayday.agents.RemoteToolsFactory
import mayday.agents.RunRepository
import mayday.alerting.AlertRepository
import mayday.audit.ports.secondary.AuditSink
import mayday.directory.ports.secondary.ProjectRepository
import mayday.directory.ports.secondary.TeamRepository
import mayday.escalation.EscalationPolicyRepository
import mayday.escalation.EscalationRepository
import mayday.escalation.Pager
import mayday.identity.TokenRepository
import mayday.identity.UserRepository
import mayday.incidents.IncidentRepository
import mayday.incidents.TimelineRepository
import mayday.oncall.OverrideRepository
import mayday.oncall.ScheduleRepository
import mayday.policy.ports.secondary.ChangeRequestRepository
import mayday.policy.ports.secondary.SettingRepository
import mayday.provisioning.GroupRepository
import mayday.runbooks.RunbookRepository
import mayday.shared.ports.secondary.EventBus
import mayday.shared.ports.secondary.Telemetry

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
