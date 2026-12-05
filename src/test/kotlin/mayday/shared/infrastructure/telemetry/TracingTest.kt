package mayday.shared.infrastructure.telemetry

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mayday.ComponentTest
import mayday.Fixture
import mayday.VERSION
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.LlmInput
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.primary.LlmSettings
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.primary.Alerts
import mayday.eventually
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.policy.domain.services.PolicyService
import mayday.shared.application.mcp.MaydayTools
import mayday.shared.application.mcp.McpServer
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.EventBus
import mayday.shared.domain.secondary.SpanKind
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.domain.secondary.inmemory.InMemorySpans
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The application emits a meaningful trace for alert intake, incident changes, agent runs and MCP tool calls. */
@ComponentTest
@Import(InMemorySpans::class)
class TracingTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val exporter: InMemorySpanExporter,
        private val tracerProvider: SdkTracerProvider,
        private val telemetry: Telemetry,
        private val alerts: Alerts,
        private val incidents: Incidents,
        private val agentRuns: AgentRuns,
        private val invocation: AgentInvocation,
        private val llmSettings: LlmSettings,
        private val policy: PolicyService,
        private val maydayTools: MaydayTools,
        private val events: EventBus,
    ) {
        private val llm get() = f.llm
        private val team get() = f.team
        private val admin get() = f.admin
        private val member get() = f.member

        private fun spans(): List<SpanData> = flushed().finishedSpanItems

        private fun flushed() = exporter.also { tracerProvider.forceFlush().join(5, TimeUnit.SECONDS) }

        private fun named(name: String) = spans().single { it.name == name }

        private fun SpanData.str(key: String) = attributes.get(AttributeKey.stringKey(key))

        /** The export is asynchronous: wait for the span instead of reading the exporter once. */
        private suspend fun awaitSpan(match: (SpanData) -> Boolean): SpanData {
            eventually { spans().any(match) }
            return spans().single(match)
        }

        private fun children(parent: SpanData) = spans().filter { it.parentSpanId == parent.spanId && it.traceId == parent.traceId }

        @Test
        fun `alert intake records the outcome and the automatic incident`() =
            suspendTest {
                asCaller(admin) { alerts.ingest(AlertSignal("DB down", Severity.SEV1, listOf("checkout"), source = "prometheus")) }
                asCaller(admin) { alerts.ingest(AlertSignal("DB down", Severity.SEV1, listOf("checkout"), source = "prometheus")) }

                val ingests = spans().filter { it.name == "alert.ingest" }
                assertEquals(listOf("created", "deduplicated"), ingests.map { it.str("mayday.alert.outcome") })
                val first = ingests.first()
                assertEquals("prometheus", first.str("mayday.alert.source"))
                assertEquals("SEV1", first.str("mayday.alert.severity"))
                assertEquals(listOf(team.id.toString()), first.attributes.get(AttributeKey.stringArrayKey("mayday.alert.team_ids")))
                val declare = children(first).single { it.name == "incident.declare" }
                assertEquals("alert", declare.str("mayday.incident.trigger"))
                assertEquals(first.str("mayday.incident.key"), declare.str("mayday.incident.key"))
            }

        @Test
        fun `agent triggers of an alert are part of the alert trace`() =
            suspendTest {
                asCaller(admin) { alerts.ingest(AlertSignal("Queue full", Severity.SEV2, listOf("checkout"), source = "prometheus")) }
                eventually { spans().any { it.name == "agent.alert_triggers" } }
                val ingest = named("alert.ingest")
                val triggers = named("agent.alert_triggers")
                assertEquals(ingest.traceId, triggers.traceId)
                assertEquals(ingest.spanId, triggers.parentSpanId)
                assertTrue(triggers.links.isEmpty(), "a child needs no link")
            }

        @Test
        fun `domain events carry the span that published them`() =
            suspendTest {
                val got = CopyOnWriteArrayList<DomainEvent>()
                events.subscribe { got += it }
                val inc =
                    asCaller(member) { incidents.declare(NewIncident("Traced event", severity = Severity.SEV3, teamIds = listOf(team.id))) }
                val declare = named("incident.declare")
                val event = got.first { it.type.startsWith("incident.") && it.subjectId == inc.id }
                assertEquals(declare.traceId, event.traceparent.split('-')[1])
                assertTrue(spans().any { it.traceId == declare.traceId && it.spanId == event.traceparent.split('-')[2] })
            }

        @Test
        fun `a run started inside a request continues the request trace`() =
            suspendTest {
                asCaller(admin) { llmSettings.updateLlm(LlmInput(apiKey = "sk-test", enabled = true)) }
                val inc =
                    asCaller(member) { incidents.declare(NewIncident("Request run", severity = Severity.SEV3, teamIds = listOf(team.id))) }
                llm.answer("Nothing to change.")
                flushed().reset()
                val run =
                    telemetry.span("POST /mayday.v1.AgentRunService/TriggerRun", kind = SpanKind.SERVER) {
                        asCaller(member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, inc.id, null, "") }
                    }
                eventually {
                    f.runs
                        .get(run.id)!!
                        .status.terminal
                }
                eventually { spans().any { it.name.startsWith("invoke_agent") } }
                val request = named("POST /mayday.v1.AgentRunService/TriggerRun")
                val invoke = spans().single { it.name.startsWith("invoke_agent") }
                assertEquals(request.traceId, invoke.traceId)
                assertEquals(request.spanId, invoke.parentSpanId)
                assertEquals(request.traceId, f.runs.get(run.id)!!.traceId, "the run opens the trace of the request")
            }

        @Test
        fun `incident status changes and denied requests are visible`() =
            suspendTest {
                val inc =
                    asCaller(
                        member,
                    ) { incidents.declare(NewIncident("Checkout slow", severity = Severity.SEV3, teamIds = listOf(team.id))) }
                asCaller(member) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.RESOLVED)) }
                val update = named("incident.update")
                assertEquals("INVESTIGATING", update.str("mayday.incident.status.from"))
                assertEquals("RESOLVED", update.str("mayday.incident.status.to"))
                assertTrue(update.events.any { it.name == "incident.resolved" })
                assertEquals("manual", named("incident.declare").str("mayday.incident.trigger"))

                val viewer = f.viewer
                runCatching {
                    asCaller(
                        viewer,
                    ) { incidents.declare(NewIncident("No", severity = Severity.SEV3, teamIds = listOf(team.id))) }
                }
                val denied = awaitSpan { it.name == "authorization.denied" && it.str("code.function.name")?.endsWith(".declare") == true }
                assertEquals(StatusCode.ERROR, denied.status.statusCode)
                assertEquals("forbidden", denied.str("error.type"))
            }

        @Test
        fun `an internal agent run is one trace with chat and tool spans`() =
            suspendTest {
                asCaller(admin) { llmSettings.updateLlm(LlmInput(apiKey = "sk-test", enabled = true)) }
                val inc =
                    asCaller(
                        member,
                    ) { incidents.declare(NewIncident("Pool exhausted", severity = Severity.SEV3, teamIds = listOf(team.id))) }
                llm.toolCall(
                    "update_incident",
                    buildJsonObject {
                        put("ref", inc.key)
                        put("status", "IDENTIFIED")
                    },
                )
                llm.answer("Summary: the pool is exhausted.")
                flushed().reset()

                val run = asCaller(member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, inc.id, null, "") }
                eventually {
                    f.runs
                        .get(run.id)!!
                        .status.terminal
                }
                eventually { spans().any { it.name.startsWith("invoke_agent") } }
                val done = f.runs.get(run.id)!!
                assertEquals(RunStatus.SUCCEEDED, done.status, done.error)

                val root = spans().single { it.name.startsWith("invoke_agent") }
                assertEquals(done.traceId, root.traceId)
                assertEquals(run.id.toString(), root.str("gen_ai.conversation.id"))
                assertEquals("invoke_agent", root.str("gen_ai.operation.name"))
                val kids = children(root)
                assertEquals(2, kids.count { it.name.startsWith("chat") })
                val tool = kids.single { it.name == "execute_tool update_incident" }
                assertEquals("update_incident", tool.str("gen_ai.tool.name"))
                val update = children(tool).single { it.name == "incident.update" }
                assertEquals("AGENT", update.str("mayday.actor.kind"))
                assertEquals("IDENTIFIED", update.str("mayday.incident.status.to"))
                assertTrue(
                    spans().none { it.attributes.get(AttributeKey.stringKey("gen_ai.tool.call.arguments")) != null },
                    "content capture is off",
                )
            }

        @Test
        fun `MCP tool calls record the tool, the caller kind and errors`() =
            suspendTest {
                val mcp = McpServer(maydayTools, VERSION, telemetry)

                fun call(
                    name: String,
                    args: JsonObject,
                ) = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", 1)
                    put("method", "tools/call")
                    putJsonObject("params") {
                        put("name", name)
                        put("arguments", args)
                    }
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

        private fun rpc(
            method: String,
            params: JsonObject = JsonObject(emptyMap()),
            id: Int = 1,
        ) = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }

        @Test
        fun `every MCP request is a span named after its method`() =
            suspendTest {
                val mcp = McpServer(maydayTools, VERSION, telemetry)
                mcp.handle(member, rpc("initialize"))
                mcp.handle(member, rpc("tools/list"))
                mcp.handle(member, rpc("ping"))
                mcp.handle(member, rpc("nope/nope"))
                mcp.handle(
                    member,
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("method", "notifications/initialized")
                    },
                )

                for (m in listOf("initialize", "tools/list", "ping")) assertEquals(m, named(m).str("mcp.method.name"))
                assertEquals("-32601", named("nope/nope").str("error.type"))
                assertEquals(StatusCode.ERROR, named("nope/nope").status.statusCode)
                assertTrue(spans().none { it.name.startsWith("notifications") })
            }

        @Test
        fun `an MCP tool call continues the trace of the caller in _meta and the domain span is below it`() =
            suspendTest {
                val mcp = McpServer(maydayTools, VERSION, telemetry)
                val caller = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
                asCaller(admin) { policy.set(Scope.ORG, null, Keys.MCP_WRITE, "true", Enforcement.NONE) }
                val args =
                    buildJsonObject {
                        put("title", "Checkout slow")
                        put("severity", "SEV3")
                        putJsonArray("teams") { add(f.team.id.toString()) }
                    }
                var http = ""
                telemetry.span("POST /mcp") {
                    http = telemetry.propagationHeaders().getValue("traceparent")
                    mcp.handle(
                        member,
                        rpc(
                            "tools/call",
                            buildJsonObject {
                                put("name", "create_incident")
                                put("arguments", args)
                                putJsonObject("_meta") { put("traceparent", caller) }
                            },
                        ),
                    )
                }
                val tool = named("tools/call create_incident")
                assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", tool.traceId)
                assertEquals("00f067aa0ba902b7", tool.parentSpanId)
                assertEquals(
                    http.split("-")[2],
                    tool.links
                        .single()
                        .spanContext.spanId,
                )
                assertEquals(listOf("incident.declare"), children(tool).map { it.name }.filter { it.startsWith("incident.") })
            }

        @Test
        fun `an MCP _meta traceparent of the same trace keeps the request span as parent`() =
            suspendTest {
                val mcp = McpServer(maydayTools, VERSION, telemetry)
                telemetry.span("POST /mcp") {
                    val tp = telemetry.propagationHeaders().getValue("traceparent")
                    mcp.handle(member, rpc("tools/list", buildJsonObject { putJsonObject("_meta") { put("traceparent", tp) } }))
                }
                assertEquals(named("POST /mcp").spanId, named("tools/list").parentSpanId)
                assertTrue(named("tools/list").links.isEmpty())
            }
    }
