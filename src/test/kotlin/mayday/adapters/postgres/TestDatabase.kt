package mayday.adapters.postgres

import mayday.shared.domain.model.Ids
import org.testcontainers.postgresql.PostgreSQLContainer

class TestDatabase private constructor(val jdbc: String, val user: String?, val password: String?) {
    /** A pool on a new schema that Flyway migrated. */
    fun freshSchema(size: Int = 8): Pool = Pool.of(migratedSchema(), user, password, size)

    /** The JDBC URL of a new schema that Flyway created and migrated, as on start. */
    fun migratedSchema(): String = newSchema().let { (schema, url) ->
        org.flywaydb.core.Flyway.configure().dataSource(url, user, password).schemas(schema).load().migrate()
        url
    }

    /** A new schema name and its JDBC URL. Flyway creates the schema on migrate. */
    fun newSchema(): Pair<String, String> = ("t_" + Ids.new().take(12)).let { it to "$jdbc${if (jdbc.contains('?')) "&" else "?"}currentSchema=$it" }

    /** A fresh container can refuse the first connections for a moment after it reports ready. */
    private fun awaitConnection() {
        repeat(50) {
            if (runCatching { java.sql.DriverManager.getConnection(jdbc, user, password).close() }.isSuccess) return
            Thread.sleep(200)
        }
    }

    companion object {
        val instance: TestDatabase by lazy {
            val url = System.getenv("MAYDAY_TEST_DATABASE_URL")
            if (!url.isNullOrBlank()) {
                TestDatabase(if (url.startsWith("jdbc:")) url else "jdbc:$url",
                    System.getenv("MAYDAY_TEST_DATABASE_USER"), System.getenv("MAYDAY_TEST_DATABASE_PASSWORD"))
            } else {
                val c = PostgreSQLContainer(System.getenv("MAYDAY_TEST_POSTGRES_IMAGE") ?: "postgres:18-alpine").apply { start() }
                TestDatabase(c.jdbcUrl, c.username, c.password).also { it.awaitConnection() }
            }
        }
    }
}
