package mayday.agents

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
import mayday.alerting.AlertSignal
import mayday.eventually
import mayday.identity.Principal
import mayday.incidents.NewIncident
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.suspendTest

@ComponentTest
class BudgetExhaustedTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    private suspend fun incident() = incidents.declare(f.member, NewIncident("Checkout down", severity = Severity.SEV3, teamIds = listOf(f.team.id)))

    @Test
    fun `HTTP 429 fails the run once, without retry, and pauses the agent`() = suspendTest {
        f.enableLlm()
        val i = incident()
        f.llm.fail(BudgetExhausted(Duration.ofMinutes(10)))
        val run = f.awaitRun(agents.trigger(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "").id)
        assertEquals(RunStatus.FAILED, run.status)
        assertTrue(run.error.contains("HTTP 429"), run.error)
        assertTrue(run.error.contains("does not retry"), run.error)
        assertEquals(1, f.llm.requests.size, "exactly one call reaches the gateway")

        val view = agents.llm(f.viewer)
        val until = assertNotNull(view.pausedUntil)
        assertTrue(until.isAfter(Instant.now().plus(Duration.ofMinutes(9))) && until.isBefore(Instant.now().plus(Duration.ofMinutes(11))))
        assertTrue(view.pauseReason.contains("429"))

        val e = assertFailsWith<Unavailable> { agents.trigger(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "") }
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
        val pausedUntil = assertNotNull(agents.llm(f.viewer).pausedUntil)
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
        f.awaitRun(agents.trigger(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "").id)
        assertNotNull(agents.llm(f.viewer).pausedUntil)
        agents.updateLlm(f.admin, LlmInput(enabled = true))
        assertNull(agents.llm(f.viewer).pausedUntil)
        f.llm.answer("Analysis done")
        assertEquals(RunStatus.SUCCEEDED, f.awaitRun(agents.trigger(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "").id).status)
    }

    @Test
    fun `a 429 from a tool goes back to the model as a tool error`() = suspendTest {
        val tool = object : ToolCatalog {
            override suspend fun tools(principal: Principal, internal: Boolean) =
                listOf(ToolSpec("gw__query", "Query metrics", buildJsonObject { put("type", "object") }))
            override suspend fun call(principal: Principal, name: String, args: JsonObject, internal: Boolean): ToolOutcome =
                if (name == "gw__query") throw BudgetExhausted(Duration.ofSeconds(30)) else ToolOutcome("Unknown tool '$name'", true)
        }
        f.extraTools += tool
        f.enableLlm()
        val i = incidents.declare(f.member, NewIncident("Latency", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
        f.llm.toolCall("gw__query", buildJsonObject { })
        f.llm.answer("The metrics tool is out of budget.")
        val run = f.awaitRun(agents.trigger(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "").id)
        assertEquals(RunStatus.SUCCEEDED, run.status)
        val result = f.llm.requests.last().messages.flatMap { it.blocks }.filterIsInstance<mayday.agents.LlmBlock.ToolResult>().single()
        assertTrue(result.isError && result.content.contains("429"))
        assertNull(agents.llm(f.viewer).pausedUntil, "a tools gateway refusal does not pause the LLM")
    }
}
