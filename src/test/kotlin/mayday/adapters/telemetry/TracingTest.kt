package mayday.adapters.telemetry

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import java.time.Instant
import java.util.ArrayDeque
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mayday.AppSettings
import mayday.TestApp
import mayday.VERSION
import mayday.adapters.mcp.McpServer
import mayday.adapters.memory.MemoryStore
import mayday.agents.AgentAction
import mayday.agents.AgentConfig
import mayday.agents.AgentDispatcher
import mayday.agents.DispatchPayload
import mayday.agents.GatewayAuth
import mayday.agents.LlmBlock
import mayday.agents.LlmConfig
import mayday.agents.LlmInput
import mayday.agents.LlmMessage
import mayday.agents.LlmProvider
import mayday.agents.LlmProviderFactory
import mayday.agents.LlmRequest
import mayday.agents.LlmResponse
import mayday.agents.LlmRole
import mayday.agents.RunStatus
import mayday.agents.ScriptedLlm
import mayday.agents.StopReason
import mayday.agents.SubjectKind
import mayday.alerting.AlertSignal
import mayday.eventually
import mayday.identity.OrgRole
import mayday.identity.TeamRole
import mayday.identity.User
import mayday.incidents.IncidentPatch
import mayday.incidents.IncidentStatus
import mayday.incidents.NewIncident
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.ports
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.junit.jupiter.api.AfterEach

/** The application emits a meaningful trace for alert intake, incident changes, agent runs and MCP tool calls. */
class TracingTest {
    /** Scripted LLM: first a tool call, then a final answer. */
    private class ScriptedLlm : LlmProvider, LlmProviderFactory {
        val script = ArrayDeque<LlmResponse>()
        override fun create(config: LlmConfig, auth: GatewayAuth) = this
        override suspend fun complete(request: LlmRequest): LlmResponse = synchronized(script) { script.pollFirst() }
            ?: LlmResponse(LlmMessage(LlmRole.ASSISTANT, listOf(LlmBlock.Text("done"))), StopReason.END)

        fun tool(name: String, input: JsonObject) = script.addLast(LlmResponse(LlmMessage(LlmRole.ASSISTANT, listOf(LlmBlock.ToolUse(Ids.new(), name, input))), StopReason.TOOL_USE))
        fun answer(text: String) = script.addLast(LlmResponse(LlmMessage(LlmRole.ASSISTANT, listOf(LlmBlock.Text(text))), StopReason.END))
    }

    private val exporter = InMemorySpanExporter.create()
    private val sdk = OpenTelemetrySdk.builder()
        .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build())
        .build()
    private val telemetry = OtelTelemetry(sdk)
    private val llm = ScriptedLlm()
    private val store = MemoryStore(null)
    private val directory = mayday.directory.domain.logic.DirectoryService(store.projects, store.teams, java.time.Clock.systemUTC())
    private val ports = store.ports().with(telemetry = telemetry, llm = llm, credentials = mayday.adapters.credentials.Credentials(), dispatcher = object : AgentDispatcher {
            override suspend fun dispatch(agent: AgentConfig, secret: String, payload: DispatchPayload) = Unit
        })
    private val app = TestApp(AppSettings(secretKey = "test-secret", publicUrl = "http://mayday.test"), ports)
    private val policy = app.policy
    private val team = runBlocking {
        app.start()
        directory.createTeam("Checkout", "checkout", directory.createProject("Payments", "payments").id)
    }
    private fun user(email: String, role: OrgRole, teams: Map<String, TeamRole> = emptyMap()) =
        User(Ids.new(), email, email.substringBefore('@'), role, teams, createdAt = Instant.now()).also { runBlocking { store.users.save(it) } }
    private val admin = app.identity.principalForUser(user("admin@example.com", OrgRole.ADMIN))
    private val member = app.identity.principalForUser(user("member@example.com", OrgRole.MEMBER, mapOf(team.id to TeamRole.MEMBER)))

    @AfterEach
    fun close() {
        app.stop()
        sdk.close()
    }

    private fun spans(): List<SpanData> = exporter.finishedSpanItems
    private fun named(name: String) = spans().single { it.name == name }
    private fun SpanData.str(key: String) = attributes.get(AttributeKey.stringKey(key))
    private fun children(parent: SpanData) = spans().filter { it.parentSpanId == parent.spanId && it.traceId == parent.traceId }

    @Test
    fun `alert intake records the outcome and the automatic incident`() = suspendTest {
        app.alerts.ingest(admin, AlertSignal("DB down", Severity.SEV1, "checkout", source = "prometheus"))
        app.alerts.ingest(admin, AlertSignal("DB down", Severity.SEV1, "checkout", source = "prometheus"))

        val ingests = spans().filter { it.name == "alert.ingest" }
        assertEquals(listOf("created", "deduplicated"), ingests.map { it.str("mayday.alert.outcome") })
        val first = ingests.first()
        assertEquals("prometheus", first.str("mayday.alert.source"))
        assertEquals("SEV1", first.str("mayday.alert.severity"))
        assertEquals(team.id, first.str("mayday.alert.team_id"))
        val declare = children(first).single { it.name == "incident.declare" }
        assertEquals("alert", declare.str("mayday.incident.trigger"))
        assertEquals(first.str("mayday.incident.key"), declare.str("mayday.incident.key"))
    }

    @Test
    fun `agent triggers of an alert are part of the alert trace`() = suspendTest {
        app.alerts.ingest(admin, AlertSignal("Queue full", Severity.SEV2, "checkout", source = "prometheus"))
        eventually { spans().any { it.name == "agent.alert_triggers" } }
        val ingest = named("alert.ingest")
        val triggers = named("agent.alert_triggers")
        assertEquals(ingest.traceId, triggers.traceId)
        assertEquals(ingest.spanId, triggers.parentSpanId)
        assertTrue(triggers.links.isEmpty(), "a child needs no link")
    }

    @Test
    fun `domain events carry the span that published them`() = suspendTest {
        val got = java.util.concurrent.CopyOnWriteArrayList<mayday.shared.domain.model.DomainEvent>()
        app.ports.events.subscribe { got += it }
        val inc = app.incidents.declare(member, NewIncident("Traced event", severity = Severity.SEV3, teamIds = listOf(team.id)))
        val declare = named("incident.declare")
        val event = got.first { it.type.startsWith("incident.") && it.subjectId == inc.id }
        assertEquals(declare.traceId, event.traceparent.split('-')[1])
        assertTrue(spans().any { it.traceId == declare.traceId && it.spanId == event.traceparent.split('-')[2] })
    }

    @Test
    fun `a run started inside a request continues the request trace`() = suspendTest {
        app.agents.updateLlm(admin, LlmInput(apiKey = "sk-test", enabled = true))
        val inc = app.incidents.declare(member, NewIncident("Request run", severity = Severity.SEV3, teamIds = listOf(team.id)))
        llm.answer("Nothing to change.")
        exporter.reset()
        val run = telemetry.span("POST /mayday.v1.AgentRunService/TriggerRun", kind = mayday.shared.ports.secondary.SpanKind.SERVER) {
            app.agents.trigger(member, AgentAction.ANALYZE, SubjectKind.INCIDENT, inc.key, null, "")
        }
        eventually { store.runs.get(run.id)!!.status.terminal }
        eventually { spans().any { it.name.startsWith("invoke_agent") } }
        val request = named("POST /mayday.v1.AgentRunService/TriggerRun")
        val invoke = spans().single { it.name.startsWith("invoke_agent") }
        assertEquals(request.traceId, invoke.traceId)
        assertEquals(request.spanId, invoke.parentSpanId)
        assertEquals(request.traceId, store.runs.get(run.id)!!.traceId, "the run opens the trace of the request")
    }

    @Test
    fun `incident status changes and denied requests are visible`() = suspendTest {
        val inc = app.incidents.declare(member, NewIncident("Checkout slow", severity = Severity.SEV3, teamIds = listOf(team.id)))
        app.incidents.update(member, inc.key, IncidentPatch(status = IncidentStatus.RESOLVED))
        val update = named("incident.update")
        assertEquals("INVESTIGATING", update.str("mayday.incident.status.from"))
        assertEquals("RESOLVED", update.str("mayday.incident.status.to"))
        assertTrue(update.events.any { it.name == "incident.resolved" })
        assertEquals("manual", named("incident.declare").str("mayday.incident.trigger"))

        val viewer = app.identity.principalForUser(user("viewer@example.com", OrgRole.VIEWER))
        runCatching { app.incidents.declare(viewer, NewIncident("No", severity = Severity.SEV3, teamIds = listOf(team.id))) }
        val denied = spans().last { it.name == "incident.declare" }
        assertEquals(StatusCode.ERROR, denied.status.statusCode)
        assertEquals("forbidden", denied.str("error.type"))
    }

    @Test
    fun `an internal agent run is one trace with chat and tool spans`() = suspendTest {
        app.agents.updateLlm(admin, LlmInput(apiKey = "sk-test", enabled = true))
        val inc = app.incidents.declare(member, NewIncident("Pool exhausted", severity = Severity.SEV3, teamIds = listOf(team.id)))
        llm.tool("update_incident", buildJsonObject { put("ref", inc.key); put("status", "IDENTIFIED") })
        llm.answer("Summary: the pool is exhausted.")
        exporter.reset()

        val run = app.agents.trigger(member, AgentAction.ANALYZE, SubjectKind.INCIDENT, inc.key, null, "")
        eventually { store.runs.get(run.id)!!.status.terminal }
        eventually { spans().any { it.name.startsWith("invoke_agent") } }
        val done = store.runs.get(run.id)!!
        assertEquals(RunStatus.SUCCEEDED, done.status, done.error)

        val root = spans().single { it.name.startsWith("invoke_agent") }
        assertEquals(done.traceId, root.traceId)
        assertEquals(run.id, root.str("gen_ai.conversation.id"))
        assertEquals("invoke_agent", root.str("gen_ai.operation.name"))
        val kids = children(root)
        assertEquals(2, kids.count { it.name.startsWith("chat") })
        val tool = kids.single { it.name == "execute_tool update_incident" }
        assertEquals("update_incident", tool.str("gen_ai.tool.name"))
        val update = children(tool).single { it.name == "incident.update" }
        assertEquals("AGENT", update.str("mayday.actor.kind"))
        assertEquals("IDENTIFIED", update.str("mayday.incident.status.to"))
        assertTrue(spans().none { it.attributes.get(AttributeKey.stringKey("gen_ai.tool.call.arguments")) != null }, "content capture is off")
    }

    @Test
    fun `MCP tool calls record the tool, the caller kind and errors`() = suspendTest {
        val mcp = McpServer(app.maydayTools, VERSION, telemetry)
        fun call(name: String, args: JsonObject) = buildJsonObject {
            put("jsonrpc", "2.0"); put("id", 1); put("method", "tools/call")
            putJsonObject("params") { put("name", name); put("arguments", args) }
        }
        mcp.handle(member, call("list_incidents", JsonObject(emptyMap())))
        mcp.handle(member, call("update_incident", buildJsonObject { put("ref", "INC-404") }))
        mcp.handle(member, call("set_setting", JsonObject(emptyMap())))

        val ok = named("tools/call list_incidents")
        assertEquals(StatusCode.UNSET, ok.status.statusCode)
        assertEquals("USER", ok.str("mayday.actor.kind"))
        assertEquals(false, ok.attributes.get(AttributeKey.booleanKey("mayday.actor.delegated")))
        assertEquals("not_found", named("tools/call update_incident").str("error.type"))
        assertEquals("-32602", named("tools/call set_setting").str("error.type"))
    }

    private fun rpc(method: String, params: JsonObject = JsonObject(emptyMap()), id: Int = 1) = buildJsonObject {
        put("jsonrpc", "2.0"); put("id", id); put("method", method); put("params", params)
    }

    @Test
    fun `every MCP request is a span named after its method`() = suspendTest {
        val mcp = McpServer(app.maydayTools, VERSION, telemetry)
        mcp.handle(member, rpc("initialize"))
        mcp.handle(member, rpc("tools/list"))
        mcp.handle(member, rpc("ping"))
        mcp.handle(member, rpc("nope/nope"))
        mcp.handle(member, buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/initialized") })

        for (m in listOf("initialize", "tools/list", "ping")) assertEquals(m, named(m).str("mcp.method.name"))
        assertEquals("-32601", named("nope/nope").str("error.type"))
        assertEquals(StatusCode.ERROR, named("nope/nope").status.statusCode)
        assertTrue(spans().none { it.name.startsWith("notifications") })
    }

    @Test
    fun `an MCP tool call continues the trace of the caller in _meta and the domain span is below it`() = suspendTest {
        val mcp = McpServer(app.maydayTools, VERSION, telemetry)
        val caller = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        policy.set(admin, Scope.ORG, "org", Keys.MCP_WRITE, "true", Enforcement.NONE)
        val args = buildJsonObject { put("title", "Checkout slow"); put("severity", "SEV3"); putJsonArray("teams") { add("checkout") } }
        var http = ""
        telemetry.span("POST /mcp") {
            http = telemetry.propagationHeaders().getValue("traceparent")
            mcp.handle(member, rpc("tools/call", buildJsonObject { put("name", "create_incident"); put("arguments", args); putJsonObject("_meta") { put("traceparent", caller) } }))
        }
        val tool = named("tools/call create_incident")
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", tool.traceId)
        assertEquals("00f067aa0ba902b7", tool.parentSpanId)
        assertEquals(http.split("-")[2], tool.links.single().spanContext.spanId)
        assertEquals(listOf("incident.declare"), children(tool).map { it.name }.filter { it.startsWith("incident.") })
    }

    @Test
    fun `an MCP _meta traceparent of the same trace keeps the request span as parent`() = suspendTest {
        val mcp = McpServer(app.maydayTools, VERSION, telemetry)
        telemetry.span("POST /mcp") {
            val tp = telemetry.propagationHeaders().getValue("traceparent")
            mcp.handle(member, rpc("tools/list", buildJsonObject { putJsonObject("_meta") { put("traceparent", tp) } }))
        }
        assertEquals(named("POST /mcp").spanId, named("tools/list").parentSpanId)
        assertTrue(named("tools/list").links.isEmpty())
    }
}
