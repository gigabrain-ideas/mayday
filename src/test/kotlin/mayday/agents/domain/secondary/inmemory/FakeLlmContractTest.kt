package mayday.agents.domain.secondary.inmemory

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import mayday.ComponentTest
import mayday.Fixture
import mayday.MaydayProperties
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AuthStyle
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.LlmInput
import mayday.agents.domain.model.LlmMessage
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmRole
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.StopReason
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.primary.LlmSettings
import mayday.agents.domain.secondary.RunRepository
import mayday.agents.infrastructure.llm.BudgetExhausted
import mayday.eventually
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.domain.secondary.inmemory.InMemorySpans
import mayday.shared.infrastructure.credentials.GatewayAuth
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The fake LLM answers one fixed reply or refuses as HTTP 429, and a refused agent run keeps its full trace. */
@ComponentTest
@Import(InMemorySpans::class)
class FakeLlmContractTest {
    private val request = LlmRequest("system", listOf(LlmMessage(LlmRole.USER, listOf(LlmBlock.Text("hi")))), emptyList())

    @Test
    fun `reply mode answers the same text to every call`() =
        suspendTest {
            val fake = FakeLlm(reply = "Same answer")
            val provider = fake.create(LlmConfig(), GatewayAuth(AuthStyle.BEARER, null))
            repeat(3) {
                val r = provider.complete(request)
                assertEquals(StopReason.END, r.response.stopReason)
                assertEquals(listOf(LlmBlock.Text("Same answer")), r.response.message.blocks)
                assertEquals(FakeLlm.MODEL, r.model)
            }
        }

    @Test
    fun `budget-exhausted mode refuses every call as HTTP 429 and tests can switch it while it runs`() =
        suspendTest {
            val fake = FakeLlm(FakeLlm.Mode.BUDGET_EXHAUSTED, retryAfter = Duration.ofSeconds(30))
            val e = assertFailsWith<BudgetExhausted> { fake.complete(request) }
            assertEquals(Duration.ofSeconds(30), e.retryAfter)
            fake.mode = FakeLlm.Mode.REPLY
            assertEquals(StopReason.END, fake.complete(request).response.stopReason)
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

    @Autowired private lateinit var f: Fixture

    @Autowired private lateinit var exporter: InMemorySpanExporter

    @Autowired private lateinit var tracerProvider: SdkTracerProvider

    @Autowired private lateinit var telemetry: Telemetry

    @Autowired private lateinit var runs: RunRepository

    @Autowired private lateinit var agentRuns: AgentRuns

    @Autowired private lateinit var invocation: AgentInvocation

    @Autowired private lateinit var llmSettings: LlmSettings

    @Autowired private lateinit var incidents: Incidents

    private fun spans(): List<SpanData> = flushed().finishedSpanItems

    private fun flushed() = exporter.also { tracerProvider.forceFlush().join(5, TimeUnit.SECONDS) }

    private fun SpanData.str(key: String) = attributes.get(AttributeKey.stringKey(key))

    @Test
    fun `an agent run refused with HTTP 429 keeps the request trace with the failed chat span`() =
        suspendTest {
            val team = f.team
            val admin = f.admin
            val member = f.member
            asCaller(admin) { llmSettings.updateLlm(LlmInput(apiKey = "placeholder", enabled = true)) }
            val inc =
                asCaller(member) { incidents.declare(NewIncident("Budget test", severity = Severity.SEV3, teamIds = listOf(team.id))) }

            val ok =
                telemetry.span("POST /analyze") {
                    asCaller(member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, inc.key, null, "") }
                }
            eventually { runs.get(ok.id)!!.status.terminal }
            assertEquals(RunStatus.SUCCEEDED, runs.get(ok.id)!!.status)

            f.llm.fail(assertFailsWith<BudgetExhausted> { FakeLlm(FakeLlm.Mode.BUDGET_EXHAUSTED).complete(request) })
            flushed().reset()
            val refused =
                telemetry.span("POST /analyze") {
                    asCaller(member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, inc.key, null, "") }
                }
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
