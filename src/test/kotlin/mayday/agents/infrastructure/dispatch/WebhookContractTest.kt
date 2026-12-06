package mayday.agents.infrastructure.dispatch

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.AlertSubject
import mayday.agents.domain.model.RunDispatch
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.alerting.domain.model.Alert
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.domain.services.Crypto
import mayday.shared.infrastructure.json.JSON
import mayday.suspendTest
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

/** Contract for push agents: what a receiver gets and how it verifies it. */
class WebhookContractTest {
    private val now = Instant.now()
    private val run =
        AgentRun(
            Ids.new(),
            Ids.new(),
            "Agent",
            AgentAction.ANALYZE,
            SubjectKind.INCIDENT,
            Ids.new(),
            "INC-1",
            trigger = RunTrigger.MANUAL,
            requestedBy = Actor.system,
            createdAt = now,
        )

    private fun agent(url: String) =
        Agent(
            Ids.new(),
            "Agent",
            kind = AgentKind.EXTERNAL,
            endpointUrl = url,
            actions = setOf(AgentAction.ANALYZE),
            createdAt = now,
            updatedAt = now,
        )

    private val alert =
        Alert(Ids.new(), "fp", "api", "Disk", severity = Severity.SEV4, teamIds = listOf(Ids.new()), firstSeenAt = now, lastSeenAt = now)
    private val payload = RunDispatch("agent_run.requested", run, "http://m", "http://m/mcp", "tok", AlertSubject(alert))

    private fun hook(
        status: Int,
        received: CompletableFuture<Triple<String, String, String>> = CompletableFuture(),
    ) = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/hook") { ex ->
            val body = ex.requestBody.readAllBytes().toString(Charsets.UTF_8)
            received.complete(
                Triple(body, ex.requestHeaders.getFirst("X-Mayday-Timestamp"), ex.requestHeaders.getFirst("X-Mayday-Signature")),
            )
            ex.sendResponseHeaders(status, -1)
            ex.close()
        }
        start()
    }

    @Test
    fun `webhook body is signed with the agent secret and timestamp`() =
        suspendTest {
            val received = CompletableFuture<Triple<String, String, String>>()
            val server = hook(204, received)
            try {
                WebhookDispatcher().dispatch(agent("http://127.0.0.1:${server.address.port}/hook"), "s3cret", payload)
                val (body, ts, sig) = received.get(5, TimeUnit.SECONDS)
                assertEquals("sha256=" + Crypto.hmacHex("s3cret", "$ts.$body"), sig)
                val parsed = JSON.parseToJsonElement(body).jsonObject
                assertEquals("tok", parsed["delegatedToken"]!!.jsonPrimitive.content)
                assertEquals(run.id.toString(), parsed["run"]!!.jsonObject["id"]!!.jsonPrimitive.content)
                assertEquals("alert", parsed["subject"]!!.jsonObject["kind"]!!.jsonPrimitive.content)
                assertEquals(
                    alert.id.toString(),
                    parsed["subject"]!!
                        .jsonObject["alert"]!!
                        .jsonObject["id"]!!
                        .jsonPrimitive.content,
                )
            } finally {
                server.stop(0)
            }
        }

    @Test
    fun `a non-2xx answer is a failed delivery`() =
        suspendTest {
            val server = hook(400)
            try {
                assertFails { WebhookDispatcher().dispatch(agent("http://127.0.0.1:${server.address.port}/hook"), "s3cret", payload) }
            } finally {
                server.stop(0)
            }
        }
}
