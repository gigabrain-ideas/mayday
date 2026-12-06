package mayday.agents.domain.primary

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.primary.Agents
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.primary.Alerts
import mayday.eventually
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The agent is an add-on: a missing, slow or out-of-budget agent never blocks alerting or incidents. */
@ComponentTest
class AgentIndependenceTest
    @Autowired
    constructor(
        private val agents: Agents,
        private val f: Fixture,
        private val agentRuns: AgentRuns,
        private val invocation: AgentInvocation,
        private val incidents: Incidents,
        private val incidentsQ: IncidentQueries,
        private val alerts: Alerts,
    ) {
        @Test
        fun `alerting and incidents work with no agent configured`() =
            suspendTest {
                assertFalse(agents.internalReady())
                val r = asCaller(f.member) { alerts.ingest(AlertSignal("Checkout errors", Severity.SEV1, listOf("checkout"))) }
                assertNotNull(r.incidentKey, "a SEV1 alert opens an incident without an agent")
                val inc = asCaller(f.viewer) { incidentsQ.get(r.alert.incidentId!!) }
                asCaller(f.member) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.RESOLVED)) }
                assertEquals(IncidentStatus.RESOLVED, asCaller(f.viewer) { incidentsQ.get(inc.id) }.status)
                val e =
                    assertFailsWith<Unavailable> {
                        asCaller(
                            f.member,
                        ) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, inc.id, null, "") }
                    }
                assertTrue(e.message!!.contains("Configure"))
                delay(100)
                assertTrue(
                    f.store.runs
                        .recent(10)
                        .isEmpty(),
                    "no agent run starts when no agent is configured",
                )
            }

        @Test
        fun `alert ingest does not wait for a hanging agent`() =
            suspendTest {
                f.enableLlm()
                f.llm.gate = CompletableDeferred()
                val r =
                    withTimeout(
                        2000,
                    ) { asCaller(f.member) { alerts.ingest(AlertSignal("Database down", Severity.SEV1, listOf("checkout"))) } }
                assertNotNull(r.incidentKey)
                eventually { f.llm.requests.isNotEmpty() }
                val run =
                    f.store.runs
                        .recent(10)
                        .single()
                assertEquals(RunStatus.RUNNING, run.status, "the agent is still busy, the incident exists already")
                f.llm.gate!!.complete(Unit)
                assertEquals(RunStatus.SUCCEEDED, f.awaitRun(run.id).status)
            }

        @Test
        fun `alert ingest succeeds when the agent fails`() =
            suspendTest {
                f.enableLlm()
                f.llm.fail(IllegalStateException("gateway down"))
                val r = asCaller(f.member) { alerts.ingest(AlertSignal("Queue backlog", Severity.SEV1, listOf("checkout"))) }
                assertNotNull(r.incidentKey)
                eventually {
                    f.store.runs
                        .recent(10)
                        .any { it.status.terminal }
                }
                assertEquals(
                    RunStatus.FAILED,
                    f.store.runs
                        .recent(10)
                        .single()
                        .status,
                )
            }
    }
