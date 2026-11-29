package mayday.contract

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlinx.coroutines.runBlocking
import mayday.AppSettings
import mayday.MaydayProperties
import mayday.adapters.llm.FakeLlm
import mayday.adapters.memory.MemoryStore
import mayday.adapters.telemetry.OtelTelemetry
import mayday.agents.AgentAction
import mayday.agents.AgentConfig
import mayday.agents.AgentDispatcher
import mayday.agents.BudgetExhausted
import mayday.agents.DispatchPayload
import mayday.agents.GatewayAuth
import mayday.agents.LlmBlock
import mayday.agents.LlmConfig
import mayday.agents.LlmInput
import mayday.agents.LlmMessage
import mayday.agents.LlmRequest
import mayday.agents.LlmRole
import mayday.agents.RunStatus
import mayday.agents.StopReason
import mayday.agents.SubjectKind
import mayday.eventually
import mayday.identity.OrgRole
import mayday.identity.TeamRole
import mayday.identity.User
import mayday.incidents.NewIncident
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.junit.jupiter.api.AfterEach
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The fake LLM answers one fixed reply or refuses as HTTP 429, and a refused agent run keeps its full trace. */
@org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
class FakeLlmTracingConfig {
    @org.springframework.context.annotation.Bean fun spanExporter(): InMemorySpanExporter = InMemorySpanExporter.create()

    @org.springframework.context.annotation.Bean(destroyMethod = "close")
    fun openTelemetrySdk(exporter: InMemorySpanExporter): OpenTelemetrySdk =
        OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()).build()

    @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
    fun otelTelemetry(sdk: OpenTelemetrySdk): mayday.shared.ports.secondary.Telemetry = OtelTelemetry(sdk)

    @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
    fun productionFakeLlm() = FakeLlm()
}

@mayday.ComponentTest
@org.springframework.context.annotation.Import(FakeLlmTracingConfig::class)
class FakeLlmContractTest {
    private val request = LlmRequest("system", listOf(LlmMessage(LlmRole.USER, listOf(LlmBlock.Text("hi")))), emptyList())

    @Test
    fun `reply mode answers the same text to every call`() = suspendTest {
        val fake = FakeLlm(reply = "Same answer")
        val provider = fake.create(LlmConfig(), GatewayAuth.none)
        repeat(3) {
            val r = provider.complete(request)
            assertEquals(StopReason.END, r.stopReason)
            assertEquals(listOf(LlmBlock.Text("Same answer")), r.message.blocks)
            assertEquals(FakeLlm.MODEL, r.model)
        }
    }

    @Test
    fun `budget-exhausted mode refuses every call as HTTP 429 and tests can switch it while it runs`() = suspendTest {
        val fake = FakeLlm(FakeLlm.Mode.BUDGET_EXHAUSTED, retryAfter = Duration.ofSeconds(30))
        val e = assertFailsWith<BudgetExhausted> { fake.complete(request) }
        assertEquals(Duration.ofSeconds(30), e.retryAfter)
        assertEquals("resource_exhausted", e.code)
        fake.mode = FakeLlm.Mode.REPLY
        assertEquals(StopReason.END, fake.complete(request).stopReason)
    }

    @Test
    fun `configuration is off by default and accepts only the known modes`() {
        assertNull(MaydayProperties.Llm().fakeLlm())
        assertEquals(FakeLlm.Mode.BUDGET_EXHAUSTED, MaydayProperties.Llm(fake = "budget-exhausted").fakeLlm()!!.mode)
        assertEquals("Hi", MaydayProperties.Llm(fake = "REPLY", fakeReply = "Hi").fakeLlm()!!.reply)
        assertFailsWith<IllegalArgumentException> { MaydayProperties.Llm(fake = "sometimes").fakeLlm() }
    }

    @Test
    fun `the fake makes the LLM ready without a credential and explicit settings win`() {
        val on = MaydayProperties.Llm(fake = "reply").environment()
        assertEquals(true, on.enabled)
        assertTrue(!on.apiKey.isNullOrEmpty())
        val off = MaydayProperties.Llm().environment()
        assertNull(off.enabled)
        assertNull(off.apiKey)
        assertEquals(false, MaydayProperties.Llm(fake = "reply", enabled = "false").environment().enabled)
    }

    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: mayday.Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var exporter: InMemorySpanExporter
    @org.springframework.beans.factory.annotation.Autowired private lateinit var telemetry: mayday.shared.ports.secondary.Telemetry
    @org.springframework.beans.factory.annotation.Autowired private lateinit var fake: FakeLlm
    @org.springframework.beans.factory.annotation.Autowired private lateinit var runs: mayday.agents.RunRepository
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService

    private fun spans(): List<SpanData> = exporter.finishedSpanItems
    private fun SpanData.str(key: String) = attributes.get(AttributeKey.stringKey(key))

    @Test
    fun `an agent run refused with HTTP 429 keeps the request trace with the failed chat span`() = suspendTest {
        val team = f.team
        val admin = f.admin
        val member = f.member
        agents.updateLlm(admin, LlmInput(apiKey = "placeholder", enabled = true))
        val inc = incidents.declare(member, NewIncident("Budget test", severity = Severity.SEV3, teamIds = listOf(team.id)))

        val ok = telemetry.span("POST /analyze") { agents.trigger(member, AgentAction.ANALYZE, SubjectKind.INCIDENT, inc.key, null, "") }
        eventually { runs.get(ok.id)!!.status.terminal }
        assertEquals(RunStatus.SUCCEEDED, runs.get(ok.id)!!.status)

        fake.mode = FakeLlm.Mode.BUDGET_EXHAUSTED
        exporter.reset()
        val refused = telemetry.span("POST /analyze") { agents.trigger(member, AgentAction.ANALYZE, SubjectKind.INCIDENT, inc.key, null, "") }
        eventually { runs.get(refused.id)!!.status.terminal }
        eventually { spans().any { it.name.startsWith("invoke_agent") } }
        val done = runs.get(refused.id)!!
        assertEquals(RunStatus.FAILED, done.status)

        val request = spans().single { it.name == "POST /analyze" }
        val run = spans().single { it.name.startsWith("invoke_agent") }
        assertEquals(request.traceId, run.traceId, "the refused run stays in the trace of the request")
        assertEquals(done.traceId, run.traceId)
        assertEquals(StatusCode.ERROR, run.status.statusCode)
        assertEquals("budget_exhausted", run.str("error.type"))
        val chat = spans().single { it.name.startsWith("chat") && it.traceId == run.traceId }
        assertEquals(StatusCode.ERROR, chat.status.statusCode)
        assertEquals("resource_exhausted", chat.str("error.type"))
        assertTrue(chat.events.any { it.name == "exception" })
    }
}
