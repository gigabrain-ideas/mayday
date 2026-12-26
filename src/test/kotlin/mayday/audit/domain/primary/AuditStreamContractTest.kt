package mayday.audit.domain.primary

import com.google.protobuf.Empty
import io.grpc.Status
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.AGENT_CLIENT
import mayday.ServerContract
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.LlmInput
import mayday.agents.domain.model.SubjectKind
import mayday.api.v1.AuditServiceGrpcKt
import mayday.api.v1.AuthServiceGrpcKt
import mayday.api.v1.Enforcement
import mayday.api.v1.EventServiceGrpcKt
import mayday.api.v1.IdRequest
import mayday.api.v1.PolicyServiceGrpcKt
import mayday.api.v1.Scope
import mayday.api.v1.SetAgentAdminRequest
import mayday.api.v1.SetSettingRequest
import mayday.api.v1.SubscribeRequest
import mayday.api.v1.UserServiceGrpcKt
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditRecord
import mayday.audit.domain.secondary.inmemory.RecordingSink
import mayday.audit.domain.services.AuditLog
import mayday.eventually
import mayday.incidents.domain.model.NewIncident
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Keys
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.testcontainers.Keycloak
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import mayday.api.v1.TokenScope as TokenScopeProto
import mayday.policy.domain.model.Enforcement as DomainEnforcement
import mayday.policy.domain.model.Scope as DomainScope

/**
 * The audit stream as an org admin's SIEM sees it: every API, MCP and tool call with actor and on-behalf-of,
 * token, policy and opt-in events, and a hash chain that verifies end to end.
 */
@TestPropertySource(properties = ["mayday.test.context=audit-stream-contract"])
class AuditStreamContractTest
    @Autowired
    constructor(
        private val sink: RecordingSink,
        private val auditLog: AuditLog,
        private val verification: AuditVerification,
    ) : ServerContract() {
        private fun unique() = UUID.randomUUID().toString().take(8)

        private suspend fun await(
            what: String,
            match: (AuditRecord) -> Boolean,
        ): AuditRecord {
            var found: AuditRecord? = null
            eventually(5000, "no audit record: $what") {
                auditLog.flush()
                found = sink.records.lastOrNull(match)
                found != null
            }
            return found!!
        }

        @Test
        fun `a denied gRPC call is recorded with the caller, credential, source and reason`() =
            suspendTest {
                val key = "INC${unique().uppercase().take(4)}"
                assertStatus(Status.Code.PERMISSION_DENIED, "forbidden") {
                    PolicyServiceGrpcKt.PolicyServiceCoroutineStub(channel).setSetting(
                        SetSettingRequest
                            .newBuilder()
                            .setScope(Scope.SCOPE_ORG)
                            .setKey(Keys.INCIDENT_PREFIX)
                            .setValue(key)
                            .setEnforcement(Enforcement.ENFORCEMENT_NONE)
                            .build(),
                        auth("member"),
                    )
                }
                val r =
                    await("denied SetSetting") { it.action == "grpc:PolicyService/SetSetting" && it.actor.email == "member@example.com" }
                assertEquals(AuditCategory.AUTHORIZATION, r.category)
                assertEquals(AuditOutcome.DENIED, r.outcome)
                assertEquals("forbidden", r.reason)
                assertEquals("access_token", r.credential)
                assertEquals("grpc", r.source.channel)
                assertEquals("127.0.0.1", r.source.ip)
                assertEquals(Keys.INCIDENT_PREFIX, r.details["req.key"])
                assertNull(r.onBehalfOf)
            }

        @Test
        fun `a call without valid credentials is recorded as anonymous and denied`() =
            suspendTest {
                assertStatus(Status.Code.UNAUTHENTICATED, "unauthenticated") {
                    AuthServiceGrpcKt.AuthServiceCoroutineStub(channel).getMe(Empty.getDefaultInstance(), bearer("not-a-token"))
                }
                val r = await("anonymous GetMe") { it.action == "grpc:AuthService/GetMe" && it.outcome == AuditOutcome.DENIED }
                assertEquals("anonymous", r.actor.type)
                assertEquals("access_token", r.credential)
                assertEquals("unauthenticated", r.reason)
            }

        @Test
        fun `policy changes carry the old and the new value`() =
            suspendTest {
                val stub = PolicyServiceGrpcKt.PolicyServiceCoroutineStub(channel)

                fun req(v: String) =
                    SetSettingRequest
                        .newBuilder()
                        .setScope(Scope.SCOPE_TEAM)
                        .setScopeId(team.id.toString())
                        .setKey(Keys.POSTMORTEM_DUE_DAYS)
                        .setValue(v)
                        .setEnforcement(Enforcement.ENFORCEMENT_NONE)
                        .build()
                stub.setSetting(req("5"), auth("lead"))
                stub.setSetting(req("3"), auth("lead"))
                val r =
                    await("setting.set") {
                        it.action == "setting.set" && it.details["value"] == "3" &&
                            it.details["scopeId"] == team.id.toString()
                    }
                assertEquals(AuditCategory.POLICY, r.category)
                assertEquals("5", r.details["previous"])
                assertEquals("lead@example.com", r.actor.email)
                assertEquals(listOf(team.id.toString()), r.teams)
            }

        @Test
        fun `admin opt-in for agents is recorded`() =
            suspendTest {
                asCaller(
                    principal("admin"),
                ) { policyService.set(DomainScope.ORG, null, Keys.AGENT_EXCHANGE_ADMIN, "true", DomainEnforcement.NONE) }
                UserServiceGrpcKt
                    .UserServiceCoroutineStub(
                        channel,
                    ).setAgentAdmin(SetAgentAdminRequest.newBuilder().setAllow(true).build(), auth("admin"))
                val r = await("agent_admin.enabled") { it.action == "agent_admin.enabled" }
                assertEquals("admin@example.com", r.actor.email)
                asCaller(
                    principal("admin"),
                ) { policyService.set(DomainScope.ORG, null, Keys.AGENT_EXCHANGE_ADMIN, "false", DomainEnforcement.NONE) }
                val cleared = await("agent_admin.cleared") { it.action == "agent_admin.cleared" }
                assertEquals("system", cleared.actor.type)
                assertTrue(userOf("admin").id.toString() in cleared.details.getValue("users"))
            }

        @Test
        fun `an agent acting on behalf of a person is recorded with both identities on every tool call`() =
            suspendTest {
                val creds =
                    asCaller(principal("admin")) {
                        agentService.create(
                            AgentInput(
                                "Auditor ${unique()}",
                                delivery = Delivery.PULL,
                                actions = setOf(AgentAction.ANALYZE),
                                clientId = AGENT_CLIENT,
                            ),
                        )
                    }
                await("agent.created") { it.action == "agent.created" && it.target?.id == creds.agent.id.toString() }
                val delegated = Keycloak.tokenThrough(AGENT_CLIENT, "member")

                val headers = mapOf("Authorization" to "Bearer $delegated", "User-Agent" to "coding-agent/1.0")
                val ok =
                    send(
                        "POST",
                        "/mcp",
                        """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"list_incidents","arguments":{"team":"${team.id}","title":"secret text"}}}""",
                        headers,
                    )
                assertEquals(200, ok.statusCode(), ok.body())
                val call = await("tool call") { it.action == "tool:list_incidents" && it.actor.id == creds.agent.id.toString() }
                assertEquals(AuditOutcome.SUCCESS, call.outcome)
                assertEquals("member@example.com", call.onBehalfOf?.email)
                assertEquals("access_token", call.credential)
                assertEquals("mcp", call.source.channel)
                assertEquals("coding-agent/1.0", call.source.userAgent)
                assertEquals(team.id.toString(), call.details["arg.team"])
                assertFalse(call.details.values.any { "secret text" in it }, "free text arguments stay out of the stream")

                send(
                    "POST",
                    "/mcp",
                    """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"set_user_role","arguments":{"user_id":"u1","role":"ADMIN"}}}""",
                    headers,
                )
                val refused = await("refused tool") { it.action == "tool:set_user_role" && it.actor.id == creds.agent.id.toString() }
                assertEquals(AuditOutcome.DENIED, refused.outcome)
                assertEquals("not_allowed", refused.reason)
                assertEquals("member@example.com", refused.onBehalfOf?.email)
                assertEquals("ADMIN", refused.details["arg.role"])
            }

        @Test
        fun `a person starts the built-in agent and its tool calls name the person and the run`() =
            suspendTest {
                asCaller(principal("admin")) { llmSettings.updateLlm(LlmInput(apiKey = "sk-test", enabled = true)) }
                val inc =
                    asCaller(principal("member")) {
                        incidentService.declare(NewIncident("Audit ${unique()}", severity = Severity.SEV3, teamIds = listOf(team.id)))
                    }
                llm.toolCall("get_incident", buildJsonObject { put("ref", JsonPrimitive(inc.key)) })
                llm.answer("Looked at it.")
                val run = asCaller(principal("member")) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, inc.id, null, "") }
                val started = await("run.started") { it.action == "run.started" && it.target?.id == run.id.toString() }
                assertEquals("member@example.com", started.actor.email)
                val tool = await("internal tool call") { it.action == "tool:get_incident" && it.runId == run.id.toString() }
                assertEquals("internal-agent", tool.source.channel)
                assertEquals("agent", tool.actor.type)
                assertEquals("member@example.com", tool.onBehalfOf?.email)
                assertEquals(inc.key, tool.details["arg.ref"])
                await("run.succeeded") { it.action == "run.succeeded" && it.target?.id == run.id.toString() }
            }

        @Test
        fun `HTTP intake is recorded`() =
            suspendTest {
                val denied =
                    send(
                        "POST",
                        "/api/v1/alerts",
                        """{"title":"x","team":"checkout"}""",
                        mapOf("Authorization" to "Bearer ${scoped("member", TokenScope.READ)}"),
                    )
                assertEquals(403, denied.statusCode())
                val r = await("denied intake") { it.action == "http:POST /api/v1/alerts" && it.outcome == AuditOutcome.DENIED }
                assertEquals("forbidden", r.reason)
                assertEquals("member@example.com", r.actor.email)
                assertEquals("http", r.source.channel)
            }

        @Test
        fun `an MCP client with a refused token is recorded as anonymous and denied`() =
            suspendTest {
                val refused = send("POST", "/mcp", "{}", mapOf("Authorization" to "Bearer not-a-token", "User-Agent" to "intruder/1.0"))
                assertEquals(401, refused.statusCode())
                val r = await("refused MCP request") { it.action == "http:POST /mcp" && it.source.userAgent == "intruder/1.0" }
                assertEquals(AuditOutcome.DENIED, r.outcome)
                assertEquals("unauthenticated", r.reason)
                assertEquals("anonymous", r.actor.type)
                assertEquals("access_token", r.credential)
                assertEquals("mcp", r.source.channel)
            }

        @Test
        fun `a client with a refused token writes the path with an encoded letter and the audit records the denied request`() =
            suspendTest {
                val channels = mapOf("/%61pi/v1/alerts" to "http", "/%6Dcp" to "mcp", "/%73cim/v2/Users" to "scim")
                for ((path, channel) in channels) {
                    val client = "encoded-${unique()}"
                    val answer = send("POST", path, "{}", mapOf("Authorization" to "Bearer not-a-token", "User-Agent" to client))
                    assertEquals(401, answer.statusCode(), answer.body())

                    val r = await("request to $path") { it.action.startsWith("http:") && it.source.userAgent == client }
                    assertEquals(AuditOutcome.DENIED, r.outcome)
                    assertEquals(channel, r.source.channel)
                }
            }

        @Test
        fun `a member sends an alert to a path with an encoded letter and the audit records the alert request`() =
            suspendTest {
                val client = "encoded-${unique()}"
                val headers = mapOf("Authorization" to "Bearer ${token("member")}", "User-Agent" to client)
                val answer = send("POST", "/%61pi/v1/alerts", """{"title":"Disk full","team":"checkout"}""", headers)
                assertEquals(201, answer.statusCode(), answer.body())

                val r = await("alert request with an encoded path") { it.action.startsWith("http:") && it.source.userAgent == client }
                assertEquals("http:POST /api/v1/alerts", r.action)
                assertEquals(AuditOutcome.SUCCESS, r.outcome)
                assertEquals("member@example.com", r.actor.email)
            }

        @Test
        fun `gRPC calls through the gateway are recorded with the peer, the forwarded address and the user agent`() =
            suspendTest {
                val md =
                    auth("viewer").apply {
                        put(
                            io.grpc.Metadata.Key
                                .of("x-forwarded-for", io.grpc.Metadata.ASCII_STRING_MARSHALLER),
                            "203.0.113.9",
                        )
                    }
                AuthServiceGrpcKt.AuthServiceCoroutineStub(channel).whoAmI(Empty.getDefaultInstance(), md)
                val rec =
                    await("forwarded WhoAmI") {
                        it.action == "grpc:AuthService/WhoAmI" && it.source.forwardedFor == "203.0.113.9" &&
                            it.actor.email == "viewer@example.com"
                    }
                assertEquals("grpc", rec.source.channel)
                assertEquals("127.0.0.1", rec.source.ip)
                assertTrue(
                    rec.source.userAgent
                        .orEmpty()
                        .contains("grpc-java"),
                    rec.source.userAgent,
                )
            }

        @Test
        fun `a client that closes its live stream is not a failure`() =
            suspendTest {
                val stream =
                    EventServiceGrpcKt
                        .EventServiceCoroutineStub(channel)
                        .subscribe(SubscribeRequest.getDefaultInstance(), auth("lead"))
                stream.first()
                val r = await("closed Subscribe") { it.action == "grpc:EventService/Subscribe" && it.actor.email == "lead@example.com" }
                assertEquals(AuditOutcome.SUCCESS, r.outcome)
                assertEquals("cancelled", r.details["status"])
                assertNull(r.reason)
            }

        @Test
        fun `only administrators read the stream status`() =
            suspendTest {
                val stub = AuditServiceGrpcKt.AuditServiceCoroutineStub(channel)
                val status = stub.getAuditStatus(Empty.getDefaultInstance(), auth("admin"))
                assertEquals("mayday.audit.v1", status.schema)
                assertEquals(listOf("recording"), status.sinksList.map { it.name })
                assertTrue(status.accepted > 0)
                assertStatus(Status.Code.PERMISSION_DENIED, "forbidden") { stub.getAuditStatus(Empty.getDefaultInstance(), auth("member")) }
            }

        @Test
        fun `the whole stream verifies`() =
            suspendTest {
                AuthServiceGrpcKt.AuthServiceCoroutineStub(channel).whoAmI(Empty.getDefaultInstance(), auth("member"))
                await("any call") { it.action == "grpc:AuthService/WhoAmI" }
                val report = verification.verify(sink.lines.asSequence(), verification.key("contract-test-secret"))
                assertTrue(report.ok, report.problems.take(5).toString())
                assertNotNull(report.instances.keys.singleOrNull())
                assertEquals(
                    1L,
                    report.instances.values
                        .single()
                        .first,
                )
            }
    }
