package mayday.agents.domain.primary

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.model.AlertSignal
import mayday.eventually
import mayday.identity.domain.model.Principal
import mayday.incidents.domain.model.NewIncident
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.primary.Incidents
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.connections.domain.primary.LlmSettings
import mayday.agents.infrastructure.llm.BudgetExhausted
import mayday.agents.domain.model.LlmBlock
import mayday.connections.domain.model.LlmInput
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.secondary.ToolCatalog
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec

@ComponentTest
class BudgetExhaustedTest {
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var agentRuns: AgentRuns
    @Autowired private lateinit var invocation: AgentInvocation
    @Autowired private lateinit var llmSettings: LlmSettings
    @Autowired private lateinit var alerts: Alerts
    @Autowired private lateinit var incidents: Incidents
    private suspend fun incident() = incidents.declare(f.member, NewIncident("Checkout down", severity = Severity.SEV3, teamIds = listOf(f.team.id)))

    @Test
    fun `HTTP 429 fails the run once, without retry, and pauses the agent`() = suspendTest {
        f.enableLlm()
        val i = incident()
        f.llm.fail(BudgetExhausted(Duration.ofMinutes(10)))
        val run = f.awaitRun(invocation.invoke(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "").id)
        assertEquals(RunStatus.FAILED, run.status)
        assertTrue(run.error.contains("HTTP 429"), run.error)
        assertTrue(run.error.contains("does not retry"), run.error)
        assertEquals(1, f.llm.requests.size, "exactly one call reaches the gateway")

        val view = llmSettings.llm(f.viewer)
        val until = assertNotNull(view.pausedUntil)
        assertTrue(until.isAfter(Instant.now().plus(Duration.ofMinutes(9))) && until.isBefore(Instant.now().plus(Duration.ofMinutes(11))))
        assertTrue(view.pauseReason.contains("429"))

        val e = assertFailsWith<Unavailable> { invocation.invoke(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "") }
        assertTrue(e.message!!.contains("budget"))
        assertEquals(1, f.llm.requests.size, "a paused agent makes no call")
    }

    @Test
    fun `a paused agent skips automatic triggers and alerting goes on`() = suspendTest {
        f.enableLlm()
        f.llm.fail(BudgetExhausted(null))
        val first = alerts.ingest(f.member, AlertSignal("Errors", Severity.SEV2, "checkout"))
        assertNotNull(first.incidentKey)
        eventually { f.store.runs.recent(10).any { it.status == RunStatus.FAILED } }
        val pausedUntil = assertNotNull(llmSettings.llm(f.viewer).pausedUntil)
        assertTrue(pausedUntil.isAfter(Instant.now().plus(Duration.ofMinutes(14))), "default pause without Retry-After is 15 minutes")

        val storm = (1..20).map { alerts.ingest(f.member, AlertSignal("Storm $it", Severity.SEV2, "checkout")) }
        assertTrue(storm.all { it.incidentKey != null }, "every alert still opens its incident")
        delay(200)
        assertEquals(1, f.store.runs.recent(50).size, "no new runs while paused")
        assertEquals(1, f.llm.requests.size)
    }

    @Test
    fun `changing the LLM settings resumes a paused agent`() = suspendTest {
        f.enableLlm()
        val i = incident()
        f.llm.fail(BudgetExhausted(Duration.ofHours(1)))
        f.awaitRun(invocation.invoke(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "").id)
        assertNotNull(llmSettings.llm(f.viewer).pausedUntil)
        llmSettings.updateLlm(f.admin, LlmInput(enabled = true))
        assertNull(llmSettings.llm(f.viewer).pausedUntil)
        f.llm.answer("Analysis done")
        assertEquals(RunStatus.SUCCEEDED, f.awaitRun(invocation.invoke(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "").id).status)
    }

    @Test
    fun `a 429 from a tool goes back to the model as a tool error`() = suspendTest {
        val tool = object : ToolCatalog {
            override suspend fun tools(principal: Principal, internal: Boolean) =
                listOf(ToolSpec("gw__query", "Query metrics", buildJsonObject { put("type", "object") }))
            override suspend fun call(principal: Principal, name: String, args: JsonObject, internal: Boolean): ToolOutcome =
                if (name == "gw__query") throw BudgetExhausted(Duration.ofSeconds(30)) else ToolOutcome("Unknown tool '$name'", true)
        }
        f.extraTools.add(tool)
        f.enableLlm()
        val i = incidents.declare(f.member, NewIncident("Latency", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
        f.llm.toolCall("gw__query", buildJsonObject { })
        f.llm.answer("The metrics tool is out of budget.")
        val run = f.awaitRun(invocation.invoke(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "").id)
        assertEquals(RunStatus.SUCCEEDED, run.status)
        val result = f.llm.requests.last().messages.flatMap { it.blocks }.filterIsInstance<LlmBlock.ToolResult>().single()
        assertTrue(result.isError && result.content.contains("429"))
        assertNull(llmSettings.llm(f.viewer).pausedUntil, "a tools gateway refusal does not pause the LLM")
    }
}
