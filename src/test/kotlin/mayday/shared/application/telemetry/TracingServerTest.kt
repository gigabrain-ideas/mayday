package mayday.shared.application.telemetry

import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.IdGenerator
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import mayday.TestServerConfig
import mayday.api.v1.DeclareIncidentRequest
import mayday.api.v1.IncidentServiceGrpcKt
import mayday.eventually
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.secondary.UserRepository
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.policy.domain.primary.Policy
import mayday.shared.application.grpc.Grpc
import mayday.shared.application.grpc.GrpcPort
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.domain.secondary.inmemory.InMemorySpans
import mayday.shared.infrastructure.telemetry.OtelTelemetry
import mayday.shared.infrastructure.testcontainers.Gateway
import mayday.shared.infrastructure.testcontainers.Keycloak
import mayday.shared.infrastructure.testcontainers.KeycloakTest
import mayday.shared.infrastructure.testcontainers.PostgresTest
import mayday.suspendTest
import org.junit.jupiter.api.TestInstance
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import mayday.api.v1.Severity as SeverityProto

/**
 * The real Spring application: server spans for HTTP and gRPC, domain spans below them, no OTLP export without an endpoint.
 * PostgreSQL, as in production: its calls resume on IO threads, so the span must live in the coroutine context.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "mayday.data-dir=none",
        "mayday.secret-key=tracing-test-secret",
        "spring.grpc.server.port=0",
        "mayday.test.context=tracing-test",
        "server.address=127.0.0.1",
        "spring.grpc.server.address=127.0.0.1",
        "management.opentelemetry.tracing.export.schedule-delay=10ms",
    ],
)
@Import(TestServerConfig::class, InMemorySpans::class)
@PostgresTest
@KeycloakTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TracingServerTest {
    @LocalServerPort private var httpPort = 0

    @Autowired private lateinit var identity: Identity

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var telemetry: Telemetry

    @Autowired private lateinit var directory: Organization

    @Autowired private lateinit var policy: Policy

    @Autowired private lateinit var exporter: InMemorySpanExporter

    @Autowired private lateinit var tracerProvider: SdkTracerProvider

    @Autowired private lateinit var grpcPort: GrpcPort

    @Autowired private lateinit var context: ApplicationContext

    private val teamId by lazy {
        runBlocking {
            (
                directory.teams().firstOrNull { it.alertLabel == "checkout" } ?: directory.createTeam(
                    "Checkout",
                    "checkout",
                    null,
                )
            ).id
        }
    }

    private val token by lazy {
        runBlocking {
            teamId
            val u = User(Ids.new(), "admin@example.com", "admin", OrgRole.ADMIN, createdAt = Instant.now()).also { users.save(it) }
            asCaller(identity.principalForUser(u)) { policy.set(Scope.ORG, null, Keys.MCP_WRITE, "true", Enforcement.NONE) }
            Keycloak.token("admin")
        }
    }

    private fun spans(): List<SpanData> = flushed().finishedSpanItems

    private fun flushed() = exporter.also { tracerProvider.forceFlush().join(5, TimeUnit.SECONDS) }

    private fun parentOf(s: SpanData) = spans().single { it.spanId == s.parentSpanId && it.traceId == s.traceId }

    @Test
    fun `without an OTLP endpoint nothing is exported over the network`() {
        val otlp =
            context.beanDefinitionNames
                .mapNotNull {
                    context.getType(it)?.name
                }.filter { Regex("Otlp\\w*(Exporter|MeterRegistry)$").containsMatchIn(it) }
        assertEquals(emptyList(), otlp)
        assertTrue(telemetry is OtelTelemetry)
        assertTrue(telemetry is OtelTelemetry)
    }

    @Test
    fun `an HTTP alert intake is a server span with the domain span below it`() =
        suspendTest {
            val r =
                HttpClient.newHttpClient().send(
                    HttpRequest
                        .newBuilder(URI("http://127.0.0.1:$httpPort/api/v1/alerts"))
                        .header("Authorization", "Bearer $token")
                        .header("Content-Type", "application/json")
                        .POST(
                            HttpRequest.BodyPublishers.ofString(
                                """{"title":"Disk full ${Ids.new()}","team":"checkout","severity":"SEV4"}""",
                            ),
                        ).build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            assertEquals(201, r.statusCode(), r.body())
            eventually { spans().any { it.name == "alert.ingest" } }
            val ingest = spans().last { it.name == "alert.ingest" }
            eventually { spans().any { it.spanId == ingest.parentSpanId } }
            assertEquals(SpanKind.SERVER, parentOf(ingest).kind)
        }

    @Test
    fun `an MCP request over HTTP continues the caller trace down to the domain span`() =
        suspendTest {
            val trace = IdGenerator.random().generateTraceId()
            val body =
                """{"jsonrpc":"2.0","id":7,"method":"tools/call",
                |"params":{"name":"create_incident","arguments":{"title":"MCP traced","severity":"SEV4",
                |"teams":["$teamId"]}}}
                """.trimMargin()
            val r =
                withContext(Dispatchers.IO) {
                    HttpClient.newHttpClient().send(
                        HttpRequest
                            .newBuilder(URI("http://127.0.0.1:$httpPort/mcp"))
                            .header(
                                "Authorization",
                                "Bearer $token",
                            ).header("Content-Type", "application/json")
                            .header("Accept", "application/json, text/event-stream")
                            .header("traceparent", "00-$trace-00f067aa0ba902b7-01")
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                        HttpResponse.BodyHandlers.ofString(),
                    )
                }
            assertEquals(200, r.statusCode(), r.body())
            eventually { spans().any { it.name == "incident.declare" && it.traceId == trace } }
            val declare = spans().single { it.name == "incident.declare" && it.traceId == trace }
            eventually { spans().any { it.spanId == declare.parentSpanId } }
            val tool = parentOf(declare)
            assertEquals("tools/call create_incident", tool.name)
            eventually { spans().any { it.spanId == tool.parentSpanId } }
            assertEquals(SpanKind.SERVER, parentOf(tool).kind)
        }

    @Test
    fun `a gRPC call is a server span with the domain span below it`() =
        suspendTest {
            val channel = ManagedChannelBuilder.forAddress("127.0.0.1", grpcPort.port).usePlaintext().build()
            try {
                val headers = Metadata().apply { put(Grpc.AUTHORIZATION, "Bearer $token") }
                IncidentServiceGrpcKt.IncidentServiceCoroutineStub(channel).declareIncident(
                    DeclareIncidentRequest
                        .newBuilder()
                        .setTitle(
                            "Traced",
                        ).setSeverity(SeverityProto.SEVERITY_SEV4)
                        .addTeamIds(teamId.toString())
                        .build(),
                    headers,
                )
            } finally {
                channel.shutdownNow()
            }
            eventually { spans().any { it.name == "incident.declare" } }
            val declare = spans().last { it.name == "incident.declare" }
            eventually { spans().any { it.spanId == declare.parentSpanId } }
            val server = parentOf(declare)
            assertEquals(SpanKind.SERVER, server.kind)
            assertTrue(server.name.contains("DeclareIncident"), server.name)
        }

    @Test
    fun `a gRPC-Web call through the gateway continues the browser trace to the gRPC server span and the domain span`() =
        suspendTest {
            val trace = IdGenerator.random().generateTraceId()
            val msg =
                DeclareIncidentRequest
                    .newBuilder()
                    .setTitle(
                        "Traced web",
                    ).setSeverity(SeverityProto.SEVERITY_SEV4)
                    .addTeamIds(teamId.toString())
                    .build()
                    .toByteArray()
            val body =
                ByteBuffer
                    .allocate(5 + msg.size)
                    .put(0)
                    .putInt(msg.size)
                    .put(msg)
                    .array()
            Gateway(httpPort, grpcPort.port, Path.of("src/test/resources/frontend")).use { gateway ->
                val r =
                    HttpClient.newHttpClient().send(
                        HttpRequest
                            .newBuilder(URI("${gateway.url}/mayday.v1.IncidentService/DeclareIncident"))
                            .header("Authorization", "Bearer $token")
                            .header("Content-Type", "application/grpc-web+proto")
                            .header("traceparent", "00-$trace-00f067aa0ba902b7-01")
                            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                            .build(),
                        HttpResponse.BodyHandlers.ofByteArray(),
                    )
                assertEquals(200, r.statusCode())
            }
            eventually { spans().any { it.name == "incident.declare" && it.traceId == trace } }
            val declare = spans().single { it.name == "incident.declare" && it.traceId == trace }
            eventually { spans().any { it.spanId == declare.parentSpanId } }
            val server = parentOf(declare)
            assertEquals(SpanKind.SERVER, server.kind)
            assertTrue(server.name.contains("DeclareIncident"), server.name)
        }
}
