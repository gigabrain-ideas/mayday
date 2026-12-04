package mayday

import mayday.shared.infrastructure.testcontainers.Postgres
import org.flywaydb.core.Flyway
import org.springframework.boot.builder.SpringApplicationBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

/**
 * Shared deployments refuse to start with the public development key, or with dev login on an address other people can reach.
 * A laptop with no database and no single sign-on starts.
 */
class StartupContractTest {
    private fun start(vararg props: String) =
        SpringApplicationBuilder(App::class.java).run(
            *(
                listOf(
                    "server.port=0",
                    "server.address=127.0.0.1",
                    "spring.grpc.server.port=0",
                    "spring.grpc.server.address=127.0.0.1",
                    "management.server.port=0",
                    "mayday.data-dir=none",
                    "mayday.audit.sinks=none",
                ) + props
            ).map { "--$it" }.toTypedArray(),
        )

    private fun assertRefused(vararg props: String) {
        val e = assertFails { start(*props).close() }
        assertTrue(generateSequence(e) { it.cause }.any { it is MissingSecretKey }, e.toString())
    }

    @Test
    fun `a database without a secret key does not start`() =
        assertRefused("mayday.database.url=postgresql://127.0.0.1:1/mayday", "mayday.secret-key=")

    private val db = Postgres

    private fun flyway(
        schema: String,
        url: String,
    ) = Flyway
        .configure()
        .dataSource(url, db.username, db.password)
        .schemas(schema)
        .load()

    private fun startOn(
        schema: String,
        url: String,
    ) = start(
        "spring.flyway.schemas=$schema",
        "mayday.database.url=$url",
        "mayday.database.user=${db.username}",
        "mayday.database.password=${db.password}",
        "mayday.secret-key=startup-test-key",
    ).close()

    @Test
    fun `a database gets the schema migrations on start`() {
        val (schema, url) = db.newSchema()
        startOn(schema, url)
        val info = flyway(schema, url).info()
        assertEquals(info.all().last().version, info.current().version)
        assertEquals(0, info.pending().size)
    }

    @Test
    fun `a laptop with no database starts with the development key`() {
        start("mayday.secret-key=").close()
    }

    @Test
    fun `without a trace endpoint spans are not recorded but keep valid trace ids`() {
        start().use { ctx ->
            val span =
                ctx
                    .getBean(io.opentelemetry.api.OpenTelemetry::class.java)
                    .getTracer("test")
                    .spanBuilder("probe")
                    .startSpan()
            assertTrue(!span.isRecording, "a span with no exporter is recorded")
            assertTrue(span.spanContext.isValid, "audit records and agent runs need a valid trace id")
            span.end()
        }
    }
}
