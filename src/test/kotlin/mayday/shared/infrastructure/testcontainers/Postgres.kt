package mayday.shared.infrastructure.testcontainers

import mayday.shared.domain.model.Ids
import org.flywaydb.core.Flyway
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager

/** One PostgreSQL for the tests that open their own connections. It runs for the whole test run. The public schema holds pg_trgm, so each test schema finds its operator classes. */
object Postgres {
    const val IMAGE = "postgres:18-alpine"

    private val container: PostgreSQLContainer =
        PostgreSQLContainer(IMAGE).apply {
            start()
            DriverManager
                .getConnection(
                    jdbcUrl,
                    username,
                    password,
                ).use { it.createStatement().execute("create extension if not exists pg_trgm") }
        }

    val jdbcUrl: String get() = container.jdbcUrl
    val username: String get() = container.username
    val password: String get() = container.password

    /** A new schema name and its JDBC URL. Flyway creates the schema on migrate. */
    fun newSchema(): Pair<String, String> =
        ("t_" + Ids.new().toString().take(12)).let {
            it to
                "$jdbcUrl${if (jdbcUrl.contains('?')) "&" else "?"}currentSchema=$it,public"
        }

    /** The JDBC URL of a new schema that Flyway created and migrated, as on start. */
    fun migratedSchema(): String =
        newSchema().let { (schema, url) ->
            Flyway
                .configure()
                .dataSource(url, username, password)
                .schemas(schema)
                .load()
                .migrate()
            url
        }
}
