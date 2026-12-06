package mayday.shared.infrastructure.testcontainers

import kotlinx.coroutines.runBlocking
import mayday.eventually
import mayday.shared.domain.model.Ids
import org.flywaydb.core.Flyway
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import java.util.concurrent.ConcurrentHashMap

/**
 * One PostgreSQL for the whole test run. Each context gets its own schema. The public schema holds pg_trgm, so each test schema finds its
 * operator classes. MAYDAY_TEST_POSTGRES_URL, _USER and _PASSWORD point the tests at a PostgreSQL that runs already (CI starts one for all
 * test workers); else a container starts. At the end of the run, each test JVM drops the schemas that it created.
 */
object Postgres {
    const val IMAGE = "postgres:18-alpine"

    private data class Server(
        val jdbcUrl: String,
        val username: String,
        val password: String,
    )

    private val server: Server =
        (
            System.getenv("MAYDAY_TEST_POSTGRES_URL")?.takeIf { it.isNotBlank() }?.let {
                Server(it, System.getenv("MAYDAY_TEST_POSTGRES_USER"), System.getenv("MAYDAY_TEST_POSTGRES_PASSWORD"))
            } ?: PostgreSQLContainer(IMAGE).run {
                start()
                Server(jdbcUrl, username, password)
            }
        ).also { s ->
            runBlocking {
                eventually(120_000, "PostgreSQL at ${s.jdbcUrl} is not ready after 2 minutes") {
                    runCatching {
                        DriverManager.getConnection(s.jdbcUrl, s.username, s.password).use {
                            it.createStatement().execute("create extension if not exists pg_trgm")
                        }
                    }.isSuccess
                }
            }
        }

    private val created = ConcurrentHashMap.newKeySet<String>()

    init {
        Runtime.getRuntime().addShutdownHook(Thread(::dropCreated))
    }

    private fun dropCreated() =
        runCatching {
            DriverManager.getConnection(jdbcUrl, username, password).use { c ->
                c.createStatement().use { s -> created.forEach { s.execute("drop schema if exists $it cascade") } }
            }
        }

    val jdbcUrl: String get() = server.jdbcUrl
    val username: String get() = server.username
    val password: String get() = server.password

    /** A new schema name and its JDBC URL. Flyway creates the schema on migrate. */
    fun newSchema(): Pair<String, String> =
        ("t_" + Ids.new().toString().take(12)).let {
            created += it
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
