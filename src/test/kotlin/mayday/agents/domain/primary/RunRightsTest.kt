package mayday.agents.domain.primary

import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmMessage
import mayday.agents.domain.model.LlmResponse
import mayday.agents.domain.model.LlmRole
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.StopReason
import mayday.agents.domain.model.SubjectKind
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.primary.Alerts
import mayday.eventually
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.agentSignIn
import mayday.organization.domain.services.asCaller
import mayday.runbooks.domain.model.AlertMatch
import mayday.runbooks.domain.model.RunbookInput
import mayday.runbooks.domain.model.RunbookStatus
import mayday.runbooks.domain.primary.RunbookQueries
import mayday.runbooks.domain.primary.Runbooks
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The rights of an agent in a run: those of the person who started it, or its own rights and team roles in an automatic run. */
@ComponentTest
class RunRightsTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val agents: Agents,
        private val agentRuns: AgentRuns,
        private val invocation: AgentInvocation,
        private val identity: Identity,
        private val incidents: Incidents,
        private val alerts: Alerts,
        private val runbooks: Runbooks,
        private val runbookQueries: RunbookQueries,
        @Value("\${mayday.agent-concurrency}") private val concurrency: Int,
    ) {
        private suspend fun incident() =
            asCaller(f.member) {
                incidents.declare(NewIncident("Checkout down", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
            }

        private suspend fun analyze(
            person: Principal,
            agentId: UUID? = null,
        ): AgentRun {
            val i = incident()
            return asCaller(person) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, agentId, "") }
        }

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

        private suspend fun disable(id: UUID) = asCaller(f.admin) { identity.updateUser(id, disabled = true) }

        /** An alert starts the built-in agent, which tries to revoke a runbook of the Checkout team. */
        private suspend fun automaticRunRevokesRunbook(): RunbookStatus {
            f.enableLlm()
            val runbook =
                asCaller(f.lead) {
                    runbooks
                        .create(RunbookInput(listOf(f.team.id), "Disk full", "1. Delete old logs.", AlertMatch("prometheus")))
                        .let { runbooks.approve(it.id, it.version) }
                }
            f.llm.toolCall("revoke_runbook", buildJsonObject { put("id", runbook.id.toString()) })
            f.llm.answer("Done.")
            asCaller(f.member) { alerts.ingest(AlertSignal("Errors", Severity.SEV2, listOf("checkout"))) }
            eventually { f.runs.recent(10).any { it.agentId == INTERNAL_AGENT_ID && it.status.terminal } }
            f.awaitBackground()
            return asCaller(f.viewer) { runbookQueries.get(runbook.id) }.status
        }

        @Test
        fun `the built-in agent leads a team and revokes a runbook of that team in an automatic run`() =
            suspendTest {
                asCaller(f.lead) { identity.setTeamMember(f.team.id, INTERNAL_AGENT_ID, TeamRole.ADMIN) }
                assertEquals(RunbookStatus.REVOKED, automaticRunRevokesRunbook())
            }

        @Test
        fun `the built-in agent is a plain team member and cannot revoke a runbook of that team`() =
            suspendTest {
                asCaller(f.lead) { identity.setTeamMember(f.team.id, INTERNAL_AGENT_ID, TeamRole.MEMBER) }
                assertEquals(RunbookStatus.APPROVED, automaticRunRevokesRunbook())
            }

        @Test
        fun `an administrator disables the person who starts a run and the built-in agent does no work`() =
            suspendTest {
                f.enableLlm()
                val signedInBefore = f.member
                val i = incident()
                disable(f.memberUser.id)
                val run =
                    asCaller(signedInBefore) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, null, "") }
                val done = f.awaitRun(run.id)
                assertEquals(RunStatus.FAILED, done.status)
                assertEquals("This account is disabled", done.error)
                assertTrue(f.llm.requests.isEmpty())
            }

        @Test
        fun `Mayday does not know the person who starts a run and the agent does not get rights of its own`() =
            suspendTest {
                f.enableLlm()
                val done = f.awaitRun(analyze(f.signedIn(f.memberUser.copy(id = UUID.randomUUID()))).id)
                assertEquals(RunStatus.FAILED, done.status)
                assertEquals("User not found", done.error)
                assertTrue(f.llm.requests.isEmpty())
            }

        @Test
        fun `a pull agent claims its queue and the run of a disabled person fails while the others go on`() =
            suspendTest {
                val agent = external(Delivery.PULL)
                val refused = analyze(f.member, agent.id)
                val good = analyze(f.lead, agent.id)
                disable(f.memberUser.id)
                val claimed = asCaller(identity.agentSignIn(agent)) { agentRuns.claim(5) }
                assertEquals(listOf(good.id), claimed.map { it.run.id })
                val failed = f.runs.get(refused.id)!!
                assertEquals(RunStatus.FAILED, failed.status)
                assertEquals("This account is disabled", failed.error)
            }

        @Test
        fun `a push agent cannot claim the run that its webhook delivers`() =
            suspendTest {
                val agent = external(Delivery.PUSH)
                var claim: Result<Any>? = null
                f.dispatcher.beforeAnswer = {
                    claim = runCatching { asCaller(identity.agentSignIn(agent)) { agentRuns.claim(5) } }
                }
                val run = analyze(f.member, agent.id)
                f.awaitBackground()
                assertFailsWith<Forbidden> { claim!!.getOrThrow() }
                assertEquals(RunStatus.DISPATCHED, f.runs.get(run.id)!!.status)
                assertTrue(f.auditSink.records.none { it.action == "run.claimed" })
            }

        @Test
        fun `a pull agent takes 5 runs when it states no limit, and at least 1 and at most 50 when it does`() =
            suspendTest {
                val agent = external(Delivery.PULL)
                val signedIn = identity.agentSignIn(agent)
                val i = incident()
                repeat(57) {
                    asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, agent.id, "") }
                }
                assertEquals(5, asCaller(signedIn) { agentRuns.claim() }.size)
                assertEquals(1, asCaller(signedIn) { agentRuns.claim(0) }.size)
                assertEquals(50, asCaller(signedIn) { agentRuns.claim(51) }.size)
            }

        /** The built-in agent works on other runs, so the run that an alert starts waits. [meanwhile] happens before that run begins. */
        private suspend fun waitingAutomaticRunRevokesRunbook(meanwhile: suspend () -> Unit): RunbookStatus {
            f.enableLlm()
            f.llm.gate = CompletableDeferred()
            val runbook =
                asCaller(f.lead) {
                    runbooks
                        .create(RunbookInput(listOf(f.team.id), "Disk full", "1. Delete old logs.", AlertMatch("prometheus")))
                        .let { runbooks.approve(it.id, it.version) }
                }
            val i = incident()
            repeat(concurrency) {
                asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, null, "Other work") }
            }
            eventually { f.llm.requests.size == concurrency }
            repeat(concurrency + 2) {
                f.llm.script.addLast { request ->
                    val revoke = "Other work" !in request.messages.toString() && request.messages.size == 1
                    val call = LlmBlock.ToolUse("1", "revoke_runbook", buildJsonObject { put("id", runbook.id.toString()) })
                    LlmResponse(
                        LlmMessage(LlmRole.ASSISTANT, listOf(if (revoke) call else LlmBlock.Text("Done."))),
                        if (revoke) StopReason.TOOL_USE else StopReason.END,
                    )
                }
            }
            asCaller(f.member) { alerts.ingest(AlertSignal("Errors", Severity.SEV2, listOf("checkout"))) }
            eventually { f.runs.recent(100).any { it.trigger == RunTrigger.AUTO && it.status == RunStatus.QUEUED } }
            meanwhile()
            f.llm.gate!!.complete(Unit)
            f.awaitBackground()
            assertTrue(
                f.runs
                    .recent(100)
                    .single { it.trigger == RunTrigger.AUTO }
                    .status.terminal,
            )
            return asCaller(f.viewer) { runbookQueries.get(runbook.id) }.status
        }

        @Test
        fun `the team lead removes the built-in agent from the team while its automatic run waits and the agent cannot revoke a runbook`() =
            suspendTest {
                asCaller(f.lead) { identity.setTeamMember(f.team.id, INTERNAL_AGENT_ID, TeamRole.ADMIN) }
                val status =
                    waitingAutomaticRunRevokesRunbook {
                        asCaller(f.lead) { identity.setTeamMember(f.team.id, INTERNAL_AGENT_ID, null) }
                    }
                assertEquals(RunbookStatus.APPROVED, status)
            }

        @Test
        fun `an administrator turns off the built-in agent while its automatic run waits and the agent does no work`() =
            suspendTest {
                waitingAutomaticRunRevokesRunbook {
                    asCaller(f.admin) {
                        agents.update(
                            INTERNAL_AGENT_ID,
                            AgentInput("Mayday agent", kind = AgentKind.INTERNAL, actions = AgentAction.entries.toSet(), enabled = false),
                        )
                    }
                }
                val run = f.runs.recent(100).single { it.trigger == RunTrigger.AUTO }
                assertEquals(RunStatus.FAILED, run.status)
                assertEquals("Mayday agent is disabled", run.error)
                assertEquals(0, f.llm.requests.count { "Other work" !in it.messages.toString() }, "LLM calls of the agent that is off")
            }

        private suspend fun changeDelivery(
            agentId: UUID,
            delivery: Delivery,
            enabled: Boolean = true,
        ) = asCaller(f.admin) {
            agents.update(
                agentId,
                AgentInput(
                    "Analyst",
                    clientId = "analyst",
                    delivery = delivery,
                    endpointUrl = "https://agent.example.com/hook",
                    enabled = enabled,
                ),
            )
        }

        @Test
        fun `an administrator changes a pull agent to push and its webhook delivers each run that waits once`() =
            suspendTest {
                val agent = external(Delivery.PULL)
                val claimed = analyze(f.member, agent.id)
                asCaller(identity.agentSignIn(agent)) { agentRuns.claim(1) }
                val waiting = List(2) { analyze(f.member, agent.id).id }

                changeDelivery(agent.id, Delivery.PUSH)
                changeDelivery(agent.id, Delivery.PUSH)
                f.awaitBackground()

                val delivered = f.dispatcher.sent.map { it.second.run.id }
                assertEquals(waiting.sorted(), delivered.sorted(), "the claimed run ${claimed.id} is not delivered again")
                assertTrue(waiting.all { f.runs.get(it)!!.status == RunStatus.DISPATCHED })
            }

        @Test
        fun `an administrator changes a push agent to pull and back while its webhook is open and the agent gets the run once`() =
            suspendTest {
                val agent = external(Delivery.PUSH)
                var changed = false
                f.dispatcher.beforeAnswer = {
                    if (!changed) {
                        changed = true
                        changeDelivery(agent.id, Delivery.PULL)
                        changeDelivery(agent.id, Delivery.PUSH)
                    }
                }
                val run = analyze(f.member, agent.id)
                f.awaitBackground()

                assertEquals(listOf(run.id), f.dispatcher.sent.map { it.second.run.id })
            }

        @Test
        fun `an administrator changes a pull agent to push and turns it off and the run that waits fails`() =
            suspendTest {
                val agent = external(Delivery.PULL)
                val waiting = analyze(f.member, agent.id)

                changeDelivery(agent.id, Delivery.PUSH, enabled = false)
                f.awaitBackground()

                val run = f.runs.get(waiting.id)!!
                assertEquals(RunStatus.FAILED, run.status)
                assertEquals("Analyst is disabled", run.error)
                assertTrue(f.dispatcher.sent.isEmpty())
            }
    }
