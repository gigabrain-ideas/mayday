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
    fun projectRepository(store: PostgresStore): mayday.directory.ports.secondary.ProjectRepository = store.projects

    @Bean
    fun teamRepository(store: PostgresStore): mayday.directory.ports.secondary.TeamRepository = store.teams

    @Bean
    fun userRepository(store: PostgresStore): mayday.identity.ports.secondary.UserRepository = store.users

    @Bean
    fun tokenRepository(store: PostgresStore): mayday.identity.ports.secondary.TokenRepository = store.tokens

    @Bean
    fun settingRepository(store: PostgresStore): mayday.policy.ports.secondary.SettingRepository = store.settings

    @Bean
    fun changeRequestRepository(store: PostgresStore): mayday.policy.ports.secondary.ChangeRequestRepository = store.changeRequests

    @Bean
    fun incidentRepository(store: PostgresStore): mayday.incidents.ports.secondary.IncidentRepository = store.incidents

    @Bean
    fun timelineRepository(store: PostgresStore): mayday.incidents.ports.secondary.TimelineRepository = store.timeline

    @Bean
    fun alertRepository(store: PostgresStore): mayday.alerting.ports.secondary.AlertRepository = store.alerts

    @Bean
    fun agentRepository(store: PostgresStore): mayday.agents.ports.secondary.AgentRepository = store.agents

    @Bean
    fun runRepository(store: PostgresStore): mayday.agents.ports.secondary.RunRepository = store.runs

    @Bean
    fun mcpServerRepository(store: PostgresStore): mayday.agents.ports.secondary.McpServerRepository = store.mcpServers

    @Bean
    fun configRepository(store: PostgresStore): mayday.agents.ports.secondary.ConfigRepository = store.config

    @Bean
    fun scheduleRepository(store: PostgresStore): mayday.oncall.ports.secondary.ScheduleRepository = store.schedules

    @Bean
    fun overrideRepository(store: PostgresStore): mayday.oncall.ports.secondary.OverrideRepository = store.overrides

    @Bean
    fun escalationPolicyRepository(store: PostgresStore): mayday.escalation.ports.secondary.EscalationPolicyRepository = store.escalationPolicies

    @Bean
    fun escalationRepository(store: PostgresStore): mayday.escalation.ports.secondary.EscalationRepository = store.escalations

    @Bean
    fun groupRepository(store: PostgresStore): mayday.identity.ports.secondary.GroupRepository = store.groups

    @Bean
    fun runbookRepository(store: PostgresStore): mayday.runbooks.ports.secondary.RunbookRepository = store.runbooks

    @Bean
    fun reportSource(store: PostgresStore): mayday.reporting.ports.secondary.ReportSource = store.reportSource

    @Bean
    fun eventBus(store: PostgresStore, telemetry: mayday.shared.ports.secondary.Telemetry): mayday.shared.ports.secondary.EventBus =
        mayday.shared.domain.logic.TracedEventBus(PgEventBus(store.pool), telemetry)
}
