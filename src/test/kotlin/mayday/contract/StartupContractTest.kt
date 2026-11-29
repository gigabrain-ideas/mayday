package mayday.contract

import mayday.MaydayApplication
import mayday.DevLoginOnSharedHost
import mayday.MissingSecretKey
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
    private fun start(vararg props: String) = SpringApplicationBuilder(MaydayApplication::class.java).run(
        *(listOf("server.port=0", "server.address=127.0.0.1", "spring.grpc.server.port=0", "spring.grpc.server.address=127.0.0.1",
            "management.server.port=0", "mayday.data-dir=none", "mayday.audit.sinks=none") + props).map { "--$it" }.toTypedArray(),
    )

    private fun assertRefused(vararg props: String) {
        val e = assertFails { start(*props).close() }
        assertTrue(generateSequence(e) { it.cause }.any { it is MissingSecretKey }, e.toString())
    }

    @Test
    fun `single sign-on without a secret key does not start`() =
        assertRefused("spring.grpc.server.inprocess.name=startup-oidc", "mayday.oidc.issuer=https://idp.invalid/realms/x", "mayday.secret-key=")

    @Test
    fun `a database without a secret key does not start`() =
        assertRefused("spring.grpc.server.inprocess.name=startup-db", "mayday.database.url=postgresql://127.0.0.1:1/mayday", "mayday.secret-key=")

    private val db by lazy { TestDatabase.instance }

    private fun flyway(schema: String, url: String, vararg locations: String) =
        Flyway.configure().dataSource(url, db.user, db.password).schemas(schema).locations("classpath:db/migration", *locations).load()

    private fun startOn(schema: String, url: String, name: String) = start("spring.grpc.server.inprocess.name=$name", "spring.flyway.schemas=$schema",
        "mayday.database.url=$url", "mayday.database.user=${db.user.orEmpty()}", "mayday.database.password=${db.password.orEmpty()}",
        "mayday.secret-key=startup-test-key").close()

    @Test
    fun `a database gets the schema migrations on start`() {
        val (schema, url) = db.newSchema()
        startOn(schema, url, "startup-flyway")
        assertEquals("1", flyway(schema, url).info().current().version.version)
    }

    @Test
    fun `the previous release starts on a schema that the next release migrated`() {
        val (schema, url) = db.newSchema()
        flyway(schema, url, "classpath:db/next").migrate()
        startOn(schema, url, "startup-flyway-rollback")
        assertEquals("2", flyway(schema, url).info().current().version.version)
    }

    @Test
    fun `a failed migration rolls back and the fixed migration applies`() {
        val (schema, url) = db.newSchema()
        assertFails { flyway(schema, url, "classpath:db/broken").migrate() }
        assertEquals("1", flyway(schema, url).info().current().version.version)
        flyway(schema, url, "classpath:db/next").migrate()
        assertEquals("2", flyway(schema, url).info().current().version.version)
    }

    @Test
    fun `a laptop with no database and no single sign-on starts with the development key`() {
        start("spring.grpc.server.inprocess.name=startup-laptop", "mayday.secret-key=").close()
    }

    @Test
    fun `dev login on an address other people can reach does not start`() {
        val e = assertFails {
            start("spring.grpc.server.inprocess.name=startup-devlogin", "mayday.dev-login=true", "mayday.public-url=https://mayday.example.com").close()
        }
        assertTrue(generateSequence(e) { it.cause }.any { it is DevLoginOnSharedHost }, e.toString())
    }

    @Test
    fun `demo mode alone does not turn on dev login`() {
        start("spring.grpc.server.inprocess.name=startup-demo", "mayday.demo=true", "mayday.public-url=https://mayday.example.com").close()
    }

    @Test
    fun `dev login on a loopback address starts`() {
        start("spring.grpc.server.inprocess.name=startup-devlogin-local", "mayday.dev-login=true", "mayday.public-url=http://127.0.0.1:8080").close()
    }

    @Test
    fun `without a trace endpoint spans are not recorded but keep valid trace ids`() {
        start("spring.grpc.server.inprocess.name=startup-tracing").use { ctx ->
            val span = ctx.getBean(io.opentelemetry.api.OpenTelemetry::class.java).getTracer("test").spanBuilder("probe").startSpan()
            assertTrue(!span.isRecording, "a span with no exporter is recorded")
            assertTrue(span.spanContext.isValid, "audit records and agent runs need a valid trace id")
            span.end()
        }
    }
}
