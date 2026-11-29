package mayday.adapters.postgres

import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import mayday.MaydayProperties
import mayday.Ports
import mayday.Storage
import mayday.directory.ports.secondary.ProjectRepository
import mayday.directory.ports.secondary.TeamRepository
import mayday.policy.ports.secondary.ChangeRequestRepository
import mayday.policy.ports.secondary.SettingRepository
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.concurrent.TimeUnit

/** MAYDAY_DATABASE_* as Spring Boot connection details. Flyway migrates `db/migration` with them. */
class PostgresConnection(private val url: String, private val user: String?, private val password: String?) : JdbcConnectionDetails, FlywayConnectionDetails {
    override fun getJdbcUrl(): String = url
    override fun getUsername(): String? = user
    override fun getPassword(): String? = password
    override fun getDriverClassName(): String = super<JdbcConnectionDetails>.getDriverClassName()
}

/** The PostgreSQL storage adapter, on when MAYDAY_DATABASE_URL is set. Flyway migrates the schema before the pools open. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'\${mayday.database.url:}' != ''")
class PostgresConfiguration {
    @Bean
    fun postgresConnection(props: MaydayProperties) =
        PostgresConnection(checkNotNull(props.database.jdbcUrl), props.database.user.ifBlank { null }, props.database.password.ifBlank { null })

    @Bean
    @DependsOnDatabaseInitialization
    fun postgresStore(props: MaydayProperties, connection: PostgresConnection, registry: MeterRegistry): PostgresStore {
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
    fun postgresStorage(store: PostgresStore) = Storage(store.ports(PgEventBus(store.pool)))

    @Bean
    fun projectRepository(store: PostgresStore): ProjectRepository = store.projects

    @Bean
    fun teamRepository(store: PostgresStore): TeamRepository = store.teams

    @Bean
    fun settingRepository(store: PostgresStore): SettingRepository = store.settings

    @Bean
    fun changeRequestRepository(store: PostgresStore): ChangeRequestRepository = store.changeRequests
}
