package mayday.adapters.memory

import mayday.MaydayProperties
import mayday.adapters.postgres.NoDatabaseConfigured
import mayday.adapters.postgres.PostgresConfiguration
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
    fun userRepository(store: MemoryStore): mayday.identity.UserRepository = store.users

    @Bean
    fun tokenRepository(store: MemoryStore): mayday.identity.TokenRepository = store.tokens

    @Bean
    fun settingRepository(store: MemoryStore): mayday.policy.ports.secondary.SettingRepository = store.settings

    @Bean
    fun changeRequestRepository(store: MemoryStore): mayday.policy.ports.secondary.ChangeRequestRepository = store.changeRequests

    @Bean
    fun incidentRepository(store: MemoryStore): mayday.incidents.IncidentRepository = store.incidents

    @Bean
    fun timelineRepository(store: MemoryStore): mayday.incidents.TimelineRepository = store.timeline

    @Bean
    fun alertRepository(store: MemoryStore): mayday.alerting.AlertRepository = store.alerts

    @Bean
    fun agentRepository(store: MemoryStore): mayday.agents.AgentRepository = store.agents

    @Bean
    fun runRepository(store: MemoryStore): mayday.agents.RunRepository = store.runs

    @Bean
    fun mcpServerRepository(store: MemoryStore): mayday.agents.McpServerRepository = store.mcpServers

    @Bean
    fun configRepository(store: MemoryStore): mayday.agents.ConfigRepository = store.config

    @Bean
    fun scheduleRepository(store: MemoryStore): mayday.oncall.ScheduleRepository = store.schedules

    @Bean
    fun overrideRepository(store: MemoryStore): mayday.oncall.OverrideRepository = store.overrides

    @Bean
    fun escalationPolicyRepository(store: MemoryStore): mayday.escalation.EscalationPolicyRepository = store.escalationPolicies

    @Bean
    fun escalationRepository(store: MemoryStore): mayday.escalation.EscalationRepository = store.escalations

    @Bean
    fun groupRepository(store: MemoryStore): mayday.provisioning.GroupRepository = store.groups

    @Bean
    fun runbookRepository(store: MemoryStore): mayday.runbooks.RunbookRepository = store.runbooks

    @Bean
    fun eventBus(telemetry: mayday.shared.ports.secondary.Telemetry): mayday.shared.ports.secondary.EventBus =
        mayday.shared.domain.logic.TracedEventBus(InProcessEventBus(), telemetry)
}
