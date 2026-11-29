package mayday.infrastructure.memory

import mayday.MaydayProperties
import mayday.infrastructure.postgres.NoDatabaseConfigured
import mayday.infrastructure.postgres.PostgresConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Conditional
import org.springframework.boot.autoconfigure.AutoConfiguration
import mayday.agents.ports.secondary.AgentRepository
import mayday.agents.ports.secondary.ConfigRepository
import mayday.agents.ports.secondary.McpServerRepository
import mayday.agents.ports.secondary.RunRepository
import mayday.alerting.ports.secondary.AlertRepository
import mayday.directory.ports.secondary.ProjectRepository
import mayday.directory.ports.secondary.TeamRepository
import mayday.escalation.ports.secondary.EscalationPolicyRepository
import mayday.escalation.ports.secondary.EscalationRepository
import mayday.identity.ports.secondary.GroupRepository
import mayday.identity.ports.secondary.TokenRepository
import mayday.identity.ports.secondary.UserRepository
import mayday.incidents.ports.secondary.IncidentRepository
import mayday.incidents.ports.secondary.TimelineRepository
import mayday.oncall.ports.secondary.OverrideRepository
import mayday.oncall.ports.secondary.ScheduleRepository
import mayday.policy.ports.secondary.ChangeRequestRepository
import mayday.policy.ports.secondary.SettingRepository
import mayday.reporting.ports.secondary.ReportSource
import mayday.runbooks.ports.secondary.RunbookRepository
import mayday.shared.domain.logic.TracedEventBus
import mayday.shared.ports.secondary.EventBus
import mayday.shared.ports.secondary.Telemetry

/** The memory storage adapter, on when no database is configured. MAYDAY_DATA_DIR keeps a journal on disk. */
@AutoConfiguration(after = [PostgresConfiguration::class])
@Conditional(NoDatabaseConfigured::class)
class MemoryConfiguration {
    @Bean
    fun memoryStore(props: MaydayProperties) = MemoryStore(props.journalDir)

    @Bean
    fun projectRepository(store: MemoryStore): ProjectRepository = store.projects

    @Bean
    fun teamRepository(store: MemoryStore): TeamRepository = store.teams

    @Bean
    fun userRepository(store: MemoryStore): UserRepository = store.users

    @Bean
    fun tokenRepository(store: MemoryStore): TokenRepository = store.tokens

    @Bean
    fun settingRepository(store: MemoryStore): SettingRepository = store.settings

    @Bean
    fun changeRequestRepository(store: MemoryStore): ChangeRequestRepository = store.changeRequests

    @Bean
    fun incidentRepository(store: MemoryStore): IncidentRepository = store.incidents

    @Bean
    fun timelineRepository(store: MemoryStore): TimelineRepository = store.timeline

    @Bean
    fun alertRepository(store: MemoryStore): AlertRepository = store.alerts

    @Bean
    fun agentRepository(store: MemoryStore): AgentRepository = store.agents

    @Bean
    fun runRepository(store: MemoryStore): RunRepository = store.runs

    @Bean
    fun mcpServerRepository(store: MemoryStore): McpServerRepository = store.mcpServers

    @Bean
    fun configRepository(store: MemoryStore): ConfigRepository = store.config

    @Bean
    fun scheduleRepository(store: MemoryStore): ScheduleRepository = store.schedules

    @Bean
    fun overrideRepository(store: MemoryStore): OverrideRepository = store.overrides

    @Bean
    fun escalationPolicyRepository(store: MemoryStore): EscalationPolicyRepository = store.escalationPolicies

    @Bean
    fun escalationRepository(store: MemoryStore): EscalationRepository = store.escalations

    @Bean
    fun groupRepository(store: MemoryStore): GroupRepository = store.groups

    @Bean
    fun runbookRepository(store: MemoryStore): RunbookRepository = store.runbooks

    @Bean
    fun reportSource(store: MemoryStore): ReportSource = store.reportSource

    @Bean
    fun eventBus(telemetry: Telemetry): EventBus =
        TracedEventBus(InProcessEventBus(), telemetry)
}
