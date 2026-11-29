package mayday.infrastructure.postgres

import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import mayday.MaydayProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Conditional
import org.springframework.boot.autoconfigure.AutoConfiguration
import java.util.concurrent.TimeUnit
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

/** MAYDAY_DATABASE_* as Spring Boot connection details. Flyway migrates `db/migration` with them. */
class PostgresConnection(private val url: String, private val user: String?, private val password: String?) : JdbcConnectionDetails, FlywayConnectionDetails {
    override fun getJdbcUrl(): String = url
    override fun getUsername(): String? = user
    override fun getPassword(): String? = password
    override fun getDriverClassName(): String = super<JdbcConnectionDetails>.getDriverClassName()
}

/** The PostgreSQL storage adapter, on when a database is configured. An auto-configuration, so it sees service connections. Flyway migrates the schema before the pools open. */
@AutoConfiguration
@Conditional(DatabaseConfigured::class)
class PostgresConfiguration {
    @Bean
    @ConditionalOnMissingBean(JdbcConnectionDetails::class)
    fun postgresConnection(props: MaydayProperties) =
        PostgresConnection(checkNotNull(props.database.jdbcUrl), props.database.user.ifBlank { null }, props.database.password.ifBlank { null })

    @Bean
    @DependsOnDatabaseInitialization
    fun postgresStore(props: MaydayProperties, connection: JdbcConnectionDetails, registry: MeterRegistry): PostgresStore {
        // Pool metrics: hikaricp_connections_* (pending = callers waiting for a connection) and the time each borrow holds a connection.
        val hold = Timer.builder("mayday.db.connection.hold").publishPercentileHistogram()
            .description("Time a caller holds a pooled database connection").register(registry)
        val metrics = MicrometerMetricsTrackerFactory(registry)
        val (url, user, password) = Triple(connection.jdbcUrl, connection.username, connection.password)
        val pool = Pool.of(url, user, password, props.database.pool, metrics) { hold.record(it, TimeUnit.NANOSECONDS) }
        val reports = Pool.of(url, user, password, props.database.reportPool, metrics, name = "mayday-reports",
            statementTimeout = PostgresStore.REPORT_STATEMENT_TIMEOUT, acquireTimeoutMs = props.database.reportAcquireTimeout.toMillis())
        return PostgresStore(pool, reports)
    }

    @Bean
    fun projectRepository(store: PostgresStore): ProjectRepository = store.projects

    @Bean
    fun teamRepository(store: PostgresStore): TeamRepository = store.teams

    @Bean
    fun userRepository(store: PostgresStore): UserRepository = store.users

    @Bean
    fun tokenRepository(store: PostgresStore): TokenRepository = store.tokens

    @Bean
    fun settingRepository(store: PostgresStore): SettingRepository = store.settings

    @Bean
    fun changeRequestRepository(store: PostgresStore): ChangeRequestRepository = store.changeRequests

    @Bean
    fun incidentRepository(store: PostgresStore): IncidentRepository = store.incidents

    @Bean
    fun timelineRepository(store: PostgresStore): TimelineRepository = store.timeline

    @Bean
    fun alertRepository(store: PostgresStore): AlertRepository = store.alerts

    @Bean
    fun agentRepository(store: PostgresStore): AgentRepository = store.agents

    @Bean
    fun runRepository(store: PostgresStore): RunRepository = store.runs

    @Bean
    fun mcpServerRepository(store: PostgresStore): McpServerRepository = store.mcpServers

    @Bean
    fun configRepository(store: PostgresStore): ConfigRepository = store.config

    @Bean
    fun scheduleRepository(store: PostgresStore): ScheduleRepository = store.schedules

    @Bean
    fun overrideRepository(store: PostgresStore): OverrideRepository = store.overrides

    @Bean
    fun escalationPolicyRepository(store: PostgresStore): EscalationPolicyRepository = store.escalationPolicies

    @Bean
    fun escalationRepository(store: PostgresStore): EscalationRepository = store.escalations

    @Bean
    fun groupRepository(store: PostgresStore): GroupRepository = store.groups

    @Bean
    fun runbookRepository(store: PostgresStore): RunbookRepository = store.runbooks

    @Bean
    fun reportSource(store: PostgresStore): ReportSource = store.reportSource

    @Bean
    fun eventBus(store: PostgresStore, telemetry: Telemetry): EventBus =
        TracedEventBus(PgEventBus(store.pool), telemetry)
}
