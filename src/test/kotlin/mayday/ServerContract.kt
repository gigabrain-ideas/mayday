package mayday

import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.primary.Agents
import mayday.agents.domain.primary.LlmSettings
import mayday.agents.domain.primary.RunQueries
import mayday.agents.domain.secondary.RunRepository
import mayday.agents.domain.secondary.inmemory.RecordingDispatcher
import mayday.agents.domain.secondary.inmemory.ScriptedLlm
import mayday.alerting.domain.primary.AlertQueries
import mayday.alerting.domain.primary.Alerts
import mayday.audit.domain.secondary.inmemory.RecordingSink
import mayday.history.domain.primary.History
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.oncall.domain.primary.EscalationQueries
import mayday.oncall.domain.primary.Escalations
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.primary.ScheduleQueries
import mayday.oncall.domain.secondary.inmemory.RecordingPager
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.OrganizationAdmin
import mayday.organization.domain.secondary.UserRepository
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.primary.Policy
import mayday.runbooks.domain.primary.RunbookQueries
import mayday.runbooks.domain.primary.Runbooks
import mayday.shared.application.grpc.CallThreads
import mayday.shared.application.grpc.Grpc
import mayday.shared.application.grpc.GrpcPort
import mayday.shared.application.mcp.MaydayTools
import mayday.shared.domain.model.Ids
import mayday.shared.domain.secondary.EventBus
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.testcontainers.Keycloak
import mayday.shared.infrastructure.testcontainers.KeycloakTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalManagementPort
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Starts the real Spring Boot application on random HTTP and gRPC ports with in-memory storage, a fake LLM and a recording dispatcher.
 * A mayday.test.context property gives a class its own context and store. Classes with equal properties share both, and [seed] resets the store.
 * Callers sign in with access tokens of the [Keycloak] realm: its users admin, lead, member and viewer are the seeded accounts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "mayday.data-dir=none",
        "mayday.secret-key=contract-test-secret",
        "mayday.admin-emails=admin@example.com",
        "mayday.audit.sinks=none",
        "spring.grpc.server.port=0",
        "server.address=127.0.0.1",
        "spring.grpc.server.address=127.0.0.1",
    ],
)
@Import(TestServerConfig::class, ScriptedLlm::class, RecordingDispatcher::class, RecordingPager::class, RecordingSink::class)
@KeycloakTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class ServerContract {
    @LocalServerPort protected var httpPort = 0

    @LocalManagementPort protected var managementPort = 0

    @Autowired protected lateinit var agentService: Agents

    @Autowired protected lateinit var identityService: Identity

    @Autowired protected lateinit var agentRuns: AgentRuns

    @Autowired protected lateinit var runQueries: RunQueries

    @Autowired protected lateinit var invocation: AgentInvocation

    @Autowired protected lateinit var llmSettings: LlmSettings

    @Autowired protected lateinit var incidentService: Incidents

    @Autowired protected lateinit var historyService: History

    @Autowired protected lateinit var incidentQueries: IncidentQueries

    @Autowired protected lateinit var alertService: Alerts

    @Autowired protected lateinit var alertQueries: AlertQueries

    @Autowired protected lateinit var onCallService: OnCallSchedules

    @Autowired protected lateinit var scheduleQueries: ScheduleQueries

    @Autowired protected lateinit var escalationService: Escalations

    @Autowired protected lateinit var escalationQueries: EscalationQueries

    @Autowired protected lateinit var runbookService: Runbooks

    @Autowired protected lateinit var runbookQueries: RunbookQueries

    @Autowired protected lateinit var maydayTools: MaydayTools

    @Autowired protected lateinit var userRepository: UserRepository

    @Autowired protected lateinit var runRepository: RunRepository

    @Autowired protected lateinit var incidentRepository: IncidentRepository

    @Autowired protected lateinit var eventBus: EventBus

    @Autowired protected lateinit var telemetry: Telemetry

    @Autowired protected lateinit var directoryService: Organization

    @Autowired protected lateinit var organizationAdmin: OrganizationAdmin

    @Autowired protected lateinit var policyService: Policy

    @Autowired protected lateinit var llm: ScriptedLlm

    @Autowired protected lateinit var dispatcher: RecordingDispatcher

    @Autowired protected lateinit var grpcPort: GrpcPort

    @Autowired protected lateinit var callThreads: CallThreads

    protected val http: HttpClient = HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build()
    protected val base get() = "http://127.0.0.1:$httpPort"
    protected lateinit var team: Team
    protected lateinit var other: Team
    private val seeded = ConcurrentHashMap<String, User>()

    protected val channel: ManagedChannel by lazy { ManagedChannelBuilder.forAddress("127.0.0.1", grpcPort.port).usePlaintext().build() }

    /** The clients connect to 127.0.0.1. If another server could bind the same loopback port, it would receive their calls. */
    @Test
    fun `no other loopback listener can take the ports of the test servers`() {
        for (port in listOf(httpPort, grpcPort.port)) {
            val shadow =
                runCatching {
                    com.sun.net.httpserver.HttpServer.create(
                        java.net.InetSocketAddress("127.0.0.1", port),
                        0,
                    )
                }.getOrNull()
            shadow?.stop(0)
            assertNull(shadow, "another server could bind 127.0.0.1:$port next to the test server")
        }
    }

    /** Classes with the same context share its store. The first class seeds a new store, and each later class seeds it again after a reset. */
    @BeforeAll
    fun seed(
        @Autowired context: ApplicationContext,
    ) {
        runBlocking {
            if (directoryService.teams().isNotEmpty()) ResetState().reset(context)
            asCaller(Principal.system) {
                val project = organizationAdmin.createProject("Payments")
                team = organizationAdmin.createTeam("Checkout", "checkout", project.id)
                other = organizationAdmin.createTeam("SRE", "sre", null)
            }
            user("admin@example.com", OrgRole.ADMIN)
            user("lead@example.com", OrgRole.MEMBER, mapOf(team.id to TeamRole.ADMIN))
            user("member@example.com", OrgRole.MEMBER, mapOf(team.id to TeamRole.MEMBER))
            user("viewer@example.com", OrgRole.VIEWER)
        }
    }

    /** One agent at a time may use the Keycloak client [AGENT_CLIENT]. The audit trail keeps earlier agents, so they stop and move to a retired client ID. */
    @BeforeEach
    fun freeAgentClient() =
        runBlocking {
            asCaller(principal("admin")) { agentService.list() }.filter { it.clientId == AGENT_CLIENT }.forEach {
                asCaller(principal("admin")) {
                    agentService.update(
                        it.id,
                        AgentInput(
                            it.name,
                            it.description,
                            it.kind,
                            it.delivery,
                            it.endpointUrl,
                            it.actions,
                            it.triggers,
                            it.role,
                            enabled = false,
                            it.instructions,
                            clientId = "retired-${it.id}",
                        ),
                    )
                }
            }
        }

    /** The service account of the agent client: the agent signs in with its client credentials. */
    protected fun agentToken(): String = Keycloak.clientToken(AGENT_CLIENT)

    @AfterAll
    fun closeChannel() {
        channel.shutdownNow()
    }

    private suspend fun user(
        email: String,
        role: OrgRole,
        teams: Map<UUID, TeamRole> = emptyMap(),
    ) {
        val u = User(Ids.new(), email, email.substringBefore('@'), role, teams, createdAt = Instant.now())
        userRepository.save(u)
        seeded[email.substringBefore('@')] = u
    }

    protected fun userOf(name: String): User = seeded.getValue(name)

    protected fun principal(name: String): Principal = identityService.principalForUser(userOf(name))

    /** The access token of a realm user, with every Mayday scope. Mayday decides what the account may do. */
    protected fun token(name: String): String = Keycloak.token(name)

    /** The access token of a realm user with only [scopes]. */
    protected fun scoped(
        name: String,
        vararg scopes: TokenScope,
    ): String = Keycloak.token(name, scopes.map { it.scope }.sorted())

    protected fun bearer(secret: String) = Metadata().apply { put(Grpc.AUTHORIZATION, "Bearer $secret") }

    protected fun auth(name: String) = bearer(token(name))

    protected suspend fun assertStatus(
        code: Status.Code,
        domainCode: String?,
        block: suspend () -> Unit,
    ): StatusException {
        val e = assertFailsWith<StatusException> { block() }
        assertEquals(code, e.status.code, e.status.toString())
        if (domainCode != null) assertEquals(domainCode, e.trailers?.get(Grpc.ERROR_CODE))
        return e
    }

    protected fun send(
        method: String,
        path: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
        contentType: String = "application/json",
    ): HttpResponse<String> {
        val b =
            HttpRequest.newBuilder(URI(base + path)).timeout(java.time.Duration.ofSeconds(30)).method(
                method,
                body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody(),
            )
        if (body != null) b.header("Content-Type", contentType)
        headers.forEach { (k, v) -> b.header(k, v) }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString())
    }

    protected fun json(r: HttpResponse<String>): JsonElement = JSON.parseToJsonElement(r.body())
}

const val AGENT_CLIENT = "agent-bot"
