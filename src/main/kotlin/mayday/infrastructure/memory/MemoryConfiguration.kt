package mayday.infrastructure.memory

import mayday.MaydayProperties
import mayday.infrastructure.postgres.NoDatabaseConfigured
import mayday.infrastructure.postgres.PostgresConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Conditional
import org.springframework.boot.autoconfigure.AutoConfiguration

/** The memory storage adapter, on when no database is configured. MAYDAY_DATA_DIR keeps a journal on disk. */
@AutoConfiguration(after = [PostgresConfiguration::class])
@Conditional(NoDatabaseConfigured::class)
class MemoryConfiguration {
    @Bean
    fun memoryStore(props: MaydayProperties) = MemoryStore(props.journalDir)

    @Bean
    fun projectRepository(store: MemoryStore): mayday.directory.ports.secondary.ProjectRepository = store.projects

    @Bean
    fun teamRepository(store: MemoryStore): mayday.directory.ports.secondary.TeamRepository = store.teams

    @Bean
    fun userRepository(store: MemoryStore): mayday.identity.ports.secondary.UserRepository = store.users

    @Bean
    fun tokenRepository(store: MemoryStore): mayday.identity.ports.secondary.TokenRepository = store.tokens

    @Bean
    fun settingRepository(store: MemoryStore): mayday.policy.ports.secondary.SettingRepository = store.settings

    @Bean
    fun changeRequestRepository(store: MemoryStore): mayday.policy.ports.secondary.ChangeRequestRepository = store.changeRequests

    @Bean
    fun incidentRepository(store: MemoryStore): mayday.incidents.ports.secondary.IncidentRepository = store.incidents

    @Bean
    fun timelineRepository(store: MemoryStore): mayday.incidents.ports.secondary.TimelineRepository = store.timeline

    @Bean
    fun alertRepository(store: MemoryStore): mayday.alerting.ports.secondary.AlertRepository = store.alerts

    @Bean
    fun agentRepository(store: MemoryStore): mayday.agents.ports.secondary.AgentRepository = store.agents

    @Bean
    fun runRepository(store: MemoryStore): mayday.agents.ports.secondary.RunRepository = store.runs

    @Bean
    fun mcpServerRepository(store: MemoryStore): mayday.agents.ports.secondary.McpServerRepository = store.mcpServers

    @Bean
    fun configRepository(store: MemoryStore): mayday.agents.ports.secondary.ConfigRepository = store.config

    @Bean
    fun scheduleRepository(store: MemoryStore): mayday.oncall.ports.secondary.ScheduleRepository = store.schedules

    @Bean
    fun overrideRepository(store: MemoryStore): mayday.oncall.ports.secondary.OverrideRepository = store.overrides

    @Bean
    fun escalationPolicyRepository(store: MemoryStore): mayday.escalation.ports.secondary.EscalationPolicyRepository = store.escalationPolicies

    @Bean
    fun escalationRepository(store: MemoryStore): mayday.escalation.ports.secondary.EscalationRepository = store.escalations

    @Bean
    fun groupRepository(store: MemoryStore): mayday.identity.ports.secondary.GroupRepository = store.groups

    @Bean
    fun runbookRepository(store: MemoryStore): mayday.runbooks.ports.secondary.RunbookRepository = store.runbooks

    @Bean
    fun reportSource(store: MemoryStore): mayday.reporting.ports.secondary.ReportSource = store.reportSource

    @Bean
    fun eventBus(telemetry: mayday.shared.ports.secondary.Telemetry): mayday.shared.ports.secondary.EventBus =
        mayday.shared.domain.logic.TracedEventBus(InProcessEventBus(), telemetry)
}
