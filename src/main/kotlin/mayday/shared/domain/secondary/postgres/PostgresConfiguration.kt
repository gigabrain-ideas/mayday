package mayday.shared.domain.secondary.postgres

import com.zaxxer.hikari.HikariDataSource
import mayday.MaydayProperties
import mayday.shared.domain.secondary.AdapterStore
import mayday.shared.domain.secondary.Store
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails
import org.springframework.boot.jdbc.DataSourceBuilder
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.boot.jdbc.autoconfigure.health.DataSourceHealthContributorAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.metrics.DataSourcePoolMetricsAutoConfiguration
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import javax.sql.DataSource

/** MAYDAY_DATABASE_* as Spring Boot connection details. Flyway migrates `db/migration` with them. */
class PostgresConnection(
    private val url: String,
    private val user: String?,
    private val password: String?,
) : JdbcConnectionDetails,
    FlywayConnectionDetails {
    override fun getJdbcUrl(): String = url

    override fun getUsername(): String? = user

    override fun getPassword(): String? = password

    override fun getDriverClassName(): String = super<JdbcConnectionDetails>.getDriverClassName()
}

/** MAYDAY_DATABASE_URL as JDBC connection details. A service connection (tests, local development) provides its own instead. */
@AutoConfiguration(afterName = ["org.springframework.boot.testcontainers.service.connection.ServiceConnectionAutoConfiguration"])
@ConditionalOnExpression("'\${mayday.database.url:}' != ''")
class PostgresConnectionConfiguration {
    @Bean
    @ConditionalOnMissingBean(JdbcConnectionDetails::class)
    fun postgresConnection(props: MaydayProperties) =
        PostgresConnection(
            checkNotNull(props.database.jdbcUrl),
            props.database.user.ifBlank { null },
            props.database.password.ifBlank { null },
        )
}

/**
 * The PostgreSQL store, on when JDBC connection details exist. Without them the memory store takes the [Store] port.
 * The pools are Spring Boot Hikari data sources: `spring.datasource.hikari.*` and `spring.datasource.reports.hikari.*` configure them.
 * Spring Boot binds their metrics (`hikaricp_connections_*`) and health. Flyway migrates the schema before the store opens.
 */
@AutoConfiguration(
    after = [PostgresConnectionConfiguration::class],
    afterName = ["org.springframework.boot.testcontainers.service.connection.ServiceConnectionAutoConfiguration"],
    before = [DataSourcePoolMetricsAutoConfiguration::class, DataSourceHealthContributorAutoConfiguration::class],
)
@ConditionalOnBean(JdbcConnectionDetails::class)
class PostgresConfiguration {
    @Bean
    @Primary
    @ConfigurationProperties("spring.datasource.hikari")
    fun dataSource(connection: JdbcConnectionDetails): HikariDataSource = hikari(connection)

    /** A report scans many rows. With its own small pool, open report pages cannot take the connections of list and detail pages. */
    @Bean
    @ConfigurationProperties("spring.datasource.reports.hikari")
    fun reportsDataSource(
        connection: JdbcConnectionDetails,
        props: MaydayProperties,
    ): HikariDataSource = hikari(connection).apply { connectionTimeout = props.database.reportAcquireTimeout.toMillis() }

    @Bean
    @DependsOnDatabaseInitialization
    fun postgresStore(
        dataSource: DataSource,
        @Qualifier("reportsDataSource") reports: DataSource,
    ): AdapterStore = PostgresStore(dataSource, reports)

    private fun hikari(connection: JdbcConnectionDetails) =
        DataSourceBuilder
            .create()
            .type(HikariDataSource::class.java)
            .driverClassName(
                connection.driverClassName,
            ).url(connection.jdbcUrl)
            .username(connection.username)
            .password(connection.password)
            .build()
}
