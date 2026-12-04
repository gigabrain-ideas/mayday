package mayday.shared.infrastructure.storage

import mayday.MaydayProperties
import mayday.agents.domain.secondary.AgentRepository
import mayday.agents.domain.secondary.LlmConfigRepository
import mayday.agents.domain.secondary.McpServerRepository
import mayday.agents.domain.secondary.RunRepository
import mayday.alerting.domain.secondary.AlertDefinitionRepository
import mayday.alerting.domain.secondary.AlertRepository
import mayday.history.domain.secondary.ActivityRepository
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.incidents.domain.secondary.ReportSource
import mayday.oncall.domain.secondary.EscalationPolicyRepository
import mayday.oncall.domain.secondary.EscalationRepository
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.organization.domain.secondary.GroupRepository
import mayday.organization.domain.secondary.ProjectRepository
import mayday.organization.domain.secondary.TeamRepository
import mayday.organization.domain.secondary.UserRepository
import mayday.policy.domain.secondary.ChangeRequestRepository
import mayday.policy.domain.secondary.SettingRepository
import mayday.runbooks.domain.secondary.RunbookRepository
import mayday.shared.domain.secondary.AdapterStore
import mayday.shared.domain.secondary.EventBus
import mayday.shared.domain.secondary.Store
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.domain.secondary.inmemory.InProcessEventBus
import mayday.shared.domain.secondary.inmemory.MemoryStore
import mayday.shared.domain.secondary.postgres.PostgresConfiguration
import mayday.shared.domain.services.TracedEventBus
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean

/** The repositories of the [Store] port. Without a PostgreSQL store, the memory store takes the port (MAYDAY_DATA_DIR keeps a journal). */
@AutoConfiguration(after = [PostgresConfiguration::class])
class StorageConfiguration {
    @Bean
    @ConditionalOnMissingBean(Store::class)
    fun memoryStore(props: MaydayProperties): AdapterStore = MemoryStore(props.journalDir)

    @Bean fun projectRepository(store: Store): ProjectRepository = store.projects

    @Bean fun teamRepository(store: Store): TeamRepository = store.teams

    @Bean fun userRepository(store: Store): UserRepository = store.users

    @Bean fun settingRepository(store: Store): SettingRepository = store.settings

    @Bean fun changeRequestRepository(store: Store): ChangeRequestRepository = store.changeRequests

    @Bean fun incidentRepository(store: Store): IncidentRepository = store.incidents

    @Bean fun activityRepository(store: Store): ActivityRepository = store.activity

    @Bean fun alertRepository(store: Store): AlertRepository = store.alerts

    @Bean fun reportSource(store: Store): ReportSource = store.reportSource

    @Bean fun agentRepository(store: Store): AgentRepository = store.agents

    @Bean fun runRepository(store: Store): RunRepository = store.runs

    @Bean fun mcpServerRepository(store: AdapterStore): McpServerRepository = store.mcpServers

    @Bean fun scheduleRepository(store: Store): ScheduleRepository = store.schedules

    @Bean fun overrideRepository(store: Store): OverrideRepository = store.overrides

    @Bean fun escalationPolicyRepository(store: Store): EscalationPolicyRepository = store.escalationPolicies

    @Bean fun runbookRepository(store: Store): RunbookRepository = store.runbooks

    @Bean fun alertDefinitionRepository(store: Store): AlertDefinitionRepository = store.alertDefinitions

    @Bean fun escalationRepository(store: Store): EscalationRepository = store.escalations

    @Bean fun groupRepository(store: Store): GroupRepository = store.groups

    @Bean fun configRepository(store: AdapterStore): LlmConfigRepository = store.config

    @Bean
    fun eventBus(telemetry: Telemetry): EventBus = TracedEventBus(InProcessEventBus(), telemetry)
}
