package mayday.adapters.telemetry

import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.data.SpanData
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import mayday.adapters.grpc.Grpc
import mayday.adapters.grpc.GrpcPort
import mayday.api.v1.DeclareIncidentRequest
import mayday.api.v1.IncidentServiceGrpcKt
import mayday.eventually
import mayday.identity.OrgRole
import mayday.identity.TokenScope
import mayday.identity.User
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.ports.secondary.Telemetry
import mayday.suspendTest
import org.junit.jupiter.api.TestInstance
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import

@TestConfiguration(proxyBeanMethods = false)
class TracingServerConfig {
    @Bean fun spanExporter(): InMemorySpanExporter = InMemorySpanExporter.create()
    @Bean fun tracingGrpcPort() = GrpcPort()

}

/** The real Spring application: server spans for HTTP and gRPC, domain spans below them, no OTLP export without an endpoint. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "mayday.data-dir=none",
        "mayday.secret-key=tracing-test-secret",
        "spring.grpc.server.port=0",
        "server.address=127.0.0.1",
        "spring.grpc.server.address=127.0.0.1",
        "spring.grpc.server.inprocess.name=tracing-test",
        "management.opentelemetry.tracing.export.schedule-delay=10ms",
    ],
)
@Import(TracingServerConfig::class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TracingServerTest {
    companion object {
        /** PostgreSQL, as in production: its calls resume on IO threads, so the span must live in the coroutine context. */
        @JvmStatic
        @org.springframework.test.context.DynamicPropertySource
        fun database(registry: org.springframework.test.context.DynamicPropertyRegistry) {
            val db = mayday.adapters.postgres.TestDatabase.instance
            registry.add("mayday.database.url") { db.migratedSchema() }
            registry.add("mayday.database.user") { db.user ?: "" }
            registry.add("mayday.database.password") { db.password ?: "" }
        }
    }

    @LocalServerPort private var httpPort = 0
    @Autowired private lateinit var identity: mayday.identity.IdentityService
    @Autowired private lateinit var users: mayday.identity.UserRepository
    @Autowired private lateinit var telemetry: Telemetry
    @Autowired private lateinit var directory: mayday.directory.ports.primary.Directory
    @Autowired private lateinit var policy: mayday.policy.ports.primary.Policy
    @Autowired private lateinit var exporter: InMemorySpanExporter
    @Autowired private lateinit var grpcPort: GrpcPort
    @Autowired private lateinit var context: ApplicationContext

    private val token by lazy {
        runBlocking {
            if (directory.teamOrNull("checkout") == null) directory.createTeam("Checkout", "checkout", null)
            val u = User(Ids.new(), "ops@example.com", "ops", OrgRole.ADMIN, createdAt = Instant.now()).also { users.save(it) }
            policy.set(identity.principalForUser(u), Scope.ORG, "org", Keys.MCP_WRITE, "true", Enforcement.NONE)
            identity.issueToken(identity.principalForUser(u), "tracing", TokenScope.entries.toSet(), null).secret
        }
    }

    private fun spans() = exporter.finishedSpanItems
    private fun parentOf(s: SpanData) = spans().single { it.spanId == s.parentSpanId && it.traceId == s.traceId }

    @Test
    fun `without an OTLP endpoint nothing is exported over the network`() {
        val otlp = context.beanDefinitionNames.mapNotNull { context.getType(it)?.name }.filter { Regex("Otlp\\w*(Exporter|MeterRegistry)$").containsMatchIn(it) }
        assertEquals(emptyList(), otlp)
        assertTrue(context.getBean(Telemetry::class.java) is OtelTelemetry)
        assertTrue(telemetry is OtelTelemetry)
    }

    @Test
    fun `an HTTP alert intake is a server span with the domain span below it`() = suspendTest {
        val r = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI("http://127.0.0.1:$httpPort/api/v1/alerts"))
                .header("Authorization", "Bearer $token").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"title":"Disk full ${Ids.new()}","team":"checkout","severity":"SEV4"}""")).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(201, r.statusCode(), r.body())
        eventually { spans().any { it.name == "alert.ingest" } }
        val ingest = spans().last { it.name == "alert.ingest" }
        eventually { spans().any { it.spanId == ingest.parentSpanId } }
        assertEquals(io.opentelemetry.api.trace.SpanKind.SERVER, parentOf(ingest).kind)
    }

    @Test
    fun `an MCP request over HTTP continues the caller trace down to the domain span`() = suspendTest {
        val trace = Ids.new()
        val body = """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"create_incident","arguments":{"title":"MCP traced","severity":"SEV4","teams":["checkout"]}}}"""
        val r = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI("http://127.0.0.1:$httpPort/mcp"))
                .header("Authorization", "Bearer $token").header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .header("traceparent", "00-$trace-00f067aa0ba902b7-01")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(200, r.statusCode(), r.body())
        eventually { spans().any { it.name == "incident.declare" && it.traceId == trace } }
        val declare = spans().single { it.name == "incident.declare" && it.traceId == trace }
        eventually { spans().any { it.spanId == declare.parentSpanId } }
        val tool = parentOf(declare)
        assertEquals("tools/call create_incident", tool.name)
        eventually { spans().any { it.spanId == tool.parentSpanId } }
        assertEquals(io.opentelemetry.api.trace.SpanKind.SERVER, parentOf(tool).kind)
    }

    @Test
    fun `a gRPC call is a server span with the domain span below it`() = suspendTest {
        val channel = ManagedChannelBuilder.forAddress("127.0.0.1", grpcPort.port).usePlaintext().build()
        try {
            val headers = Metadata().apply { put(Grpc.AUTHORIZATION, "Bearer $token") }
            IncidentServiceGrpcKt.IncidentServiceCoroutineStub(channel).declareIncident(
                DeclareIncidentRequest.newBuilder().setTitle("Traced").setSeverity(mayday.api.v1.Severity.SEVERITY_SEV4).addTeamIds("checkout").build(), headers,
            )
        } finally {
            channel.shutdownNow()
        }
        eventually { spans().any { it.name == "incident.declare" } }
        val declare = spans().last { it.name == "incident.declare" }
        eventually { spans().any { it.spanId == declare.parentSpanId } }
        val server = parentOf(declare)
        assertEquals(io.opentelemetry.api.trace.SpanKind.SERVER, server.kind)
        assertTrue(server.name.contains("DeclareIncident"), server.name)
    }

    @Test
    fun `a gRPC-Web call is an HTTP server span with the gRPC server span and the domain span below it`() = suspendTest {
        val msg = DeclareIncidentRequest.newBuilder().setTitle("Traced web").setSeverity(mayday.api.v1.Severity.SEVERITY_SEV4).addTeamIds("checkout").build().toByteArray()
        val body = java.nio.ByteBuffer.allocate(5 + msg.size).put(0).putInt(msg.size).put(msg).array()
        val r = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI("http://127.0.0.1:$httpPort/mayday.v1.IncidentService/DeclareIncident"))
                .header("Authorization", "Bearer $token").header("Content-Type", "application/grpc-web+proto")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
            HttpResponse.BodyHandlers.ofByteArray(),
        )
        assertEquals(200, r.statusCode())
        eventually { spans().any { it.name == "incident.declare" && it.traceId != "" && spans().count { s -> s.traceId == it.traceId && s.kind == io.opentelemetry.api.trace.SpanKind.SERVER } >= 2 } }
    }
}
