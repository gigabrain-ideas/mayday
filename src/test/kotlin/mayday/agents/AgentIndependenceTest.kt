package mayday.agents

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.AlertSignal
import mayday.eventually
import mayday.incidents.IncidentStatus
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.suspendTest

/** The agent is an add-on: a missing, slow or out-of-budget agent never blocks alerting or incidents. */
@ComponentTest
class AgentIndependenceTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @Test
    fun `alerting and incidents work with no agent configured`() = suspendTest {
        assertFalse(agents.internalReady())
        val r = alerts.ingest(f.member, AlertSignal("Checkout errors", Severity.SEV1, "checkout"))
        assertNotNull(r.incidentKey, "a SEV1 alert opens an incident without an agent")
        val inc = incidents.get(f.viewer, r.incidentKey!!)
        incidents.update(f.member, inc.key, mayday.incidents.IncidentPatch(status = IncidentStatus.RESOLVED))
        assertEquals(IncidentStatus.RESOLVED, incidents.get(f.viewer, inc.key).status)
        val e = assertFailsWith<Unavailable> { agents.trigger(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, inc.key, null, "") }
        assertTrue(e.message!!.contains("Configure"))
        delay(100)
        assertTrue(f.store.runs.recent(10).isEmpty(), "no agent run starts when no agent is configured")
    }

    @Test
    fun `alert ingest does not wait for a hanging agent`() = suspendTest {
        f.enableLlm()
        f.llm.gate = CompletableDeferred()
        val r = withTimeout(2000) { alerts.ingest(f.member, AlertSignal("Database down", Severity.SEV1, "checkout")) }
        assertNotNull(r.incidentKey)
        eventually { f.llm.requests.isNotEmpty() }
        val run = f.store.runs.recent(10).single()
        assertEquals(RunStatus.RUNNING, run.status, "the agent is still busy, the incident exists already")
        f.llm.gate!!.complete(Unit)
        assertEquals(RunStatus.SUCCEEDED, f.awaitRun(run.id).status)
    }

    @Test
    fun `alert ingest succeeds when the agent fails`() = suspendTest {
        f.enableLlm()
        f.llm.fail(IllegalStateException("gateway down"))
        val r = alerts.ingest(f.member, AlertSignal("Queue backlog", Severity.SEV1, "checkout"))
        assertNotNull(r.incidentKey)
        eventually { f.store.runs.recent(10).any { it.status.terminal } }
        assertEquals(RunStatus.FAILED, f.store.runs.recent(10).single().status)
    }
}
