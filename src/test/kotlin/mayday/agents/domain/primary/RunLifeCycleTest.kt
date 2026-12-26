package mayday.agents.domain.primary

import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.services.RunExecutor
import mayday.eventually
import mayday.history.domain.model.Subject
import mayday.history.domain.primary.History
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.agentSignIn
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.inmemory.TestClock
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import java.time.Duration
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A run ends once: what happens after the end changes nothing, and nobody works on a run that ended. */
@ComponentTest
class RunLifeCycleTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val agents: Agents,
        private val agentRuns: AgentRuns,
        private val invocation: AgentInvocation,
        private val identity: Identity,
        private val incidents: Incidents,
        private val histories: History,
        private val executor: RunExecutor,
        private val clock: TestClock,
        @Value("\${mayday.agent-concurrency}") private val concurrency: Int,
    ) {
        private suspend fun incident() =
            asCaller(f.member) {
                incidents.declare(NewIncident("Checkout down", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
            }

        private suspend fun analyze(
            incidentId: UUID,
            agentId: UUID? = null,
        ) = asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, incidentId, agentId, "") }

        private suspend fun cancel(runId: UUID) = asCaller(f.member) { agentRuns.cancel(runId) }

        private suspend fun external(delivery: Delivery) =
            asCaller(f.admin) {
                agents.create(
                    AgentInput(
                        "Analyst",
                        clientId = "analyst",
                        delivery = delivery,
                        endpointUrl = "https://agent.example.com/hook".takeIf { delivery == Delivery.PUSH },
                    ),
                )
            }.agent

        private suspend fun status(runId: UUID) = f.runs.get(runId)!!.status

        private suspend fun history(incidentId: UUID) = asCaller(f.viewer) { histories.list(Subject.incident(incidentId)) }.map { it.text }

        @Test
        fun `a person cancels a run while the model thinks and the built-in agent does no further step`() =
            suspendTest {
                f.enableLlm()
                f.llm.gate = CompletableDeferred()
                val i = incident()
                f.llm.toolCall(
                    "add_timeline_entry",
                    buildJsonObject {
                        put("ref", i.key)
                        put("text", "Restarted the pool")
                    },
                )
                f.llm.answer("Summary: the pool is exhausted.")
                val run = analyze(i.id)
                eventually { f.llm.requests.size == 1 }

                assertEquals(RunStatus.CANCELLED, cancel(run.id).status)
                f.llm.gate!!.complete(Unit)
                f.awaitBackground()

                assertEquals(RunStatus.CANCELLED, status(run.id))
                assertEquals(1, f.llm.requests.size, "no LLM turn after the cancel")
                assertTrue(history(i.id).none { it == "Restarted the pool" }, "no tool call after the cancel")
                assertEquals("Cancelled by member", f.runs.get(run.id)!!.error)
            }

        @Test
        fun `the model gives its report after a person cancelled the run and the report is not recorded`() =
            suspendTest {
                f.enableLlm()
                f.llm.gate = CompletableDeferred()
                f.llm.answer("Summary: the pool is exhausted.")
                val i = incident()
                val run = analyze(i.id)
                eventually { f.llm.requests.size == 1 }
                cancel(run.id)
                f.llm.gate!!.complete(Unit)
                f.awaitBackground()

                assertEquals(RunStatus.CANCELLED, status(run.id))
                assertTrue(history(i.id).none { it.startsWith("Summary") })
                eventually { f.auditSink.records.any { it.action == "run.cancelled" } }
                assertTrue(f.auditSink.records.none { it.action == "run.succeeded" }, "the audit trail has one end of the run")
            }

        @Test
        fun `a person cancels a run that waits for a free agent and the run never starts`() =
            suspendTest {
                f.enableLlm()
                f.llm.gate = CompletableDeferred()
                val i = incident()
                repeat(concurrency) { analyze(i.id) }
                eventually { f.llm.requests.size == concurrency }
                val waiting = analyze(i.id)
                assertEquals(RunStatus.QUEUED, waiting.status)

                cancel(waiting.id)
                f.llm.gate!!.complete(Unit)
                f.awaitBackground()

                assertEquals(RunStatus.CANCELLED, status(waiting.id))
                assertEquals(concurrency, f.llm.requests.size, "the cancelled run makes no LLM call")
            }

        @Test
        fun `a person cancels a run before its webhook goes out and the push agent receives nothing`() =
            suspendTest {
                external(Delivery.PUSH)
                val agent = f.store.agents.byClientId("analyst")!!
                f.dispatcher.fail = true
                val template = f.awaitRun(analyze(incident().id, agent.id).id)
                f.dispatcher.fail = false
                val cancelled = template.copy(id = UUID.randomUUID(), status = RunStatus.CANCELLED, version = 1)
                f.runs.save(cancelled, null)

                executor.start(cancelled)
                f.awaitBackground()

                assertTrue(f.dispatcher.sent.isEmpty())
                assertEquals(RunStatus.CANCELLED, status(cancelled.id))
            }

        @Test
        fun `a push agent reports its result before its webhook answers and the run stays finished`() =
            suspendTest {
                val agent = external(Delivery.PUSH)
                f.dispatcher.beforeAnswer = {
                    asCaller(identity.agentSignIn(agent)) { agentRuns.complete(it.run.id, true, "Root cause found", "") }
                }
                val run = analyze(incident().id, agent.id)
                f.awaitBackground()

                val done = f.runs.get(run.id)!!
                assertEquals(RunStatus.SUCCEEDED, done.status)
                assertEquals("Root cause found", done.output)
                assertFailsWith<Conflict> { asCaller(identity.agentSignIn(agent)) { agentRuns.complete(run.id, false, "", "again") } }
            }

        @Test
        fun `a push agent reports progress before its webhook answers and the run stays running`() =
            suspendTest {
                val agent = external(Delivery.PUSH)
                f.dispatcher.beforeAnswer = {
                    asCaller(identity.agentSignIn(agent)) { agentRuns.progress(it.run.id, "Reading logs") }
                }
                val run = analyze(incident().id, agent.id)
                f.awaitBackground()
                assertEquals(RunStatus.RUNNING, status(run.id))
            }

        @Test
        fun `a push agent reports its result and then its webhook fails and the result stays`() =
            suspendTest {
                val agent = external(Delivery.PUSH)
                f.dispatcher.beforeAnswer = {
                    asCaller(identity.agentSignIn(agent)) { agentRuns.complete(it.run.id, true, "Root cause found", "") }
                    throw IllegalStateException("connection closed")
                }
                val i = incident()
                val run = analyze(i.id, agent.id)
                f.awaitBackground()

                assertEquals(RunStatus.SUCCEEDED, status(run.id))
                assertTrue(history(i.id).none { it.contains("failed") }, "the history has one end of the run")
            }

        @Test
        fun `an agent cannot report on a run that a person cancelled`() =
            suspendTest {
                val agent = external(Delivery.PULL)
                val run = analyze(incident().id, agent.id)
                val signedIn = identity.agentSignIn(agent)
                asCaller(signedIn) { agentRuns.claim(5) }
                cancel(run.id)

                assertFailsWith<Conflict> { asCaller(signedIn) { agentRuns.progress(run.id, "Reading logs") } }
                assertFailsWith<Conflict> { asCaller(signedIn) { agentRuns.complete(run.id, true, "Root cause found", "") } }
                assertFailsWith<Conflict> { asCaller(f.lead) { agentRuns.approve(run.id) } }
                agentRuns.reapStale(Duration.ZERO)
                assertEquals(RunStatus.CANCELLED, cancel(run.id).status, "a second cancel changes nothing")
            }

        @Test
        fun `an agent reports progress on a long run and the run fails only when the agent then reports nothing for 30 minutes`() =
            suspendTest {
                val agent = external(Delivery.PULL)
                val run = analyze(incident().id, agent.id)
                val signedIn = identity.agentSignIn(agent)
                asCaller(signedIn) { agentRuns.claim(5) }
                clock.advance(Duration.ofMinutes(20))
                asCaller(signedIn) { agentRuns.progress(run.id, "Reading logs") }

                clock.advance(Duration.ofMinutes(30))
                agentRuns.reapStale(Duration.ofMinutes(30))
                assertEquals(RunStatus.RUNNING, status(run.id), f.runs.get(run.id)!!.error)

                clock.advance(Duration.ofSeconds(1))
                agentRuns.reapStale(Duration.ofMinutes(30))
                assertEquals(RunStatus.FAILED, status(run.id))
            }
    }
