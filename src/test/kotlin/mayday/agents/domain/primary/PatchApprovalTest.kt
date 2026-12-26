package mayday.agents.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.primary.Agents
import mayday.agents.domain.primary.RunQueries
import mayday.eventually
import mayday.history.domain.model.Subject
import mayday.history.domain.primary.History
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.Principal
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.agentSignIn
import mayday.organization.domain.primary.delegatedSignIn
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unauthenticated
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** `agents.patch_requires_approval`: a patch from an agent is not done until a person approves it. */
@ComponentTest
class PatchApprovalTest
    @Autowired
    constructor(
        private val agents: Agents,
        private val f: Fixture,
        private val history: History,
        private val agentRuns: AgentRuns,
        private val agentRunsQ: RunQueries,
        private val invocation: AgentInvocation,
        private val identity: Identity,
        private val incidents: Incidents,
        private val incidentsQ: IncidentQueries,
    ) {
        private suspend fun incident() =
            asCaller(f.member) {
                incidents.declare(NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
            }

        private suspend fun patchAgent() =
            asCaller(f.admin) {
                agents.create(
                    AgentInput(
                        "Fixer",
                        clientId = "fixer",
                        endpointUrl = "https://agent.example.com/hook",
                        actions = setOf(AgentAction.PATCH),
                    ),
                )
            }

        private suspend fun awaitStatus(
            id: UUID,
            status: RunStatus,
        ) = eventually(message = "run $id did not reach $status") {
            f.store.runs
                .get(id)!!
                .status == status
        }

        @Test
        fun `a reported patch waits for approval by default and the agent loses its token`() =
            suspendTest {
                val creds = patchAgent()
                val i = incident()
                val run = asCaller(f.member) { invocation.invoke(AgentAction.PATCH, SubjectKind.INCIDENT, i.id, creds.agent.id, "") }
                assertTrue(run.requiresApproval)
                eventually { f.dispatcher.sent.isNotEmpty() }
                val payload =
                    f.dispatcher.sent
                        .single()
                        .second
                assertTrue(payload.run.requiresApproval)
                val agent = identity.agentSignIn(creds.agent)

                val waiting = asCaller(agent) { agentRuns.complete(run.id, true, "PR #12 opened", "") }
                assertEquals(RunStatus.AWAITING_APPROVAL, waiting.status)
                assertFailsWith<Unauthenticated> {
                    identity.delegatedSignIn(
                        f.memberUser,
                        f.delegations.delegationOf(payload.delegatedToken!!),
                    )
                }
                assertFailsWith<Conflict> { asCaller(agent) { agentRuns.complete(run.id, true, "merged", "") } }
                assertFailsWith<Conflict> { asCaller(agent) { agentRuns.progress(run.id, "merging") } }
                assertTrue(
                    asCaller(f.viewer) { history.list(Subject.incident(i.id)) }.any {
                        it.text.contains("PR #12 opened") &&
                            it.text.contains("approval")
                    },
                )
            }

        @Test
        fun `only a person with write access approves or rejects a patch`() =
            suspendTest {
                val creds = patchAgent()
                val run =
                    asCaller(f.member) { invocation.invoke(AgentAction.PATCH, SubjectKind.INCIDENT, incident().id, creds.agent.id, "") }
                eventually { f.dispatcher.sent.isNotEmpty() }
                val agent = identity.agentSignIn(creds.agent)
                asCaller(agent) { agentRuns.complete(run.id, true, "PR #12 opened", "") }

                assertFailsWith<Forbidden> { asCaller(agent) { agentRuns.approve(run.id) } }
                assertFailsWith<Forbidden> { asCaller(f.viewer) { agentRuns.approve(run.id) } }
                assertFailsWith<Forbidden> { asCaller(Principal.system) { agentRuns.approve(run.id) } }

                val approved = asCaller(f.lead) { agentRuns.approve(run.id) }
                assertEquals(RunStatus.SUCCEEDED, approved.status)
                assertEquals(f.teamAdminUser.id, approved.approvedBy?.id)
                assertNotNull(approved.approvedAt)
                assertFailsWith<Conflict> { asCaller(f.lead) { agentRuns.approve(run.id) } }
                assertFailsWith<Conflict> { asCaller(f.lead) { agentRuns.reject(run.id, "too late") } }
                eventually { f.auditSink.records.any { it.action == "run.approved" && it.target?.id == run.id.toString() } }
            }

        @Test
        fun `a rejected patch ends as rejected with the reason`() =
            suspendTest {
                val creds = patchAgent()
                val i = incident()
                val run = asCaller(f.member) { invocation.invoke(AgentAction.PATCH, SubjectKind.INCIDENT, i.id, creds.agent.id, "") }
                eventually { f.dispatcher.sent.isNotEmpty() }
                asCaller(identity.agentSignIn(creds.agent)) { agentRuns.complete(run.id, true, "PR #12 opened", "") }

                val rejected = asCaller(f.member) { agentRuns.reject(run.id, "Changes the wrong service") }
                assertEquals(RunStatus.REJECTED, rejected.status)
                assertTrue(rejected.status.terminal)
                assertTrue(rejected.error.contains("Changes the wrong service"))
                assertTrue(
                    asCaller(f.viewer) { history.list(Subject.incident(i.id)) }.any {
                        it.text.contains("rejected") &&
                            it.text.contains("Changes the wrong service")
                    },
                )
                eventually { f.auditSink.records.any { it.action == "run.rejected" && it.target?.id == run.id.toString() } }
            }

        @Test
        fun `runs that wait for approval are not reaped as stale`() =
            suspendTest {
                val creds = patchAgent()
                val run =
                    asCaller(f.member) { invocation.invoke(AgentAction.PATCH, SubjectKind.INCIDENT, incident().id, creds.agent.id, "") }
                eventually { f.dispatcher.sent.isNotEmpty() }
                asCaller(identity.agentSignIn(creds.agent)) { agentRuns.complete(run.id, true, "PR #12 opened", "") }
                agentRuns.reapStale(java.time.Duration.ZERO)
                assertEquals(RunStatus.AWAITING_APPROVAL, asCaller(f.viewer) { agentRunsQ.run(run.id) }.status)
            }

        @Test
        fun `with the policy off a reported patch is done at once`() =
            suspendTest {
                asCaller(f.admin) { f.policy.set(Scope.TEAM, f.team.id, Keys.AGENT_PATCH_APPROVAL, "false", Enforcement.NONE) }
                val creds = patchAgent()
                val run =
                    asCaller(f.member) { invocation.invoke(AgentAction.PATCH, SubjectKind.INCIDENT, incident().id, creds.agent.id, "") }
                assertFalse(run.requiresApproval)
                eventually { f.dispatcher.sent.isNotEmpty() }
                val done = asCaller(identity.agentSignIn(creds.agent)) { agentRuns.complete(run.id, true, "PR #12 merged", "") }
                assertEquals(RunStatus.SUCCEEDED, done.status)
            }

        @Test
        fun `the strictest team applies to an incident of many teams`() =
            suspendTest {
                asCaller(f.admin) { f.policy.set(Scope.TEAM, f.team.id, Keys.AGENT_PATCH_APPROVAL, "false", Enforcement.NONE) }
                val creds = patchAgent()
                val i =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Both", severity = Severity.SEV2, teamIds = listOf(f.team.id, f.other.id))) }
                val run = asCaller(f.member) { invocation.invoke(AgentAction.PATCH, SubjectKind.INCIDENT, i.id, creds.agent.id, "") }
                assertTrue(run.requiresApproval)
            }

        @Test
        fun `other actions never wait for approval`() =
            suspendTest {
                val creds =
                    asCaller(f.admin) {
                        agents.create(
                            AgentInput(
                                "Analyst",
                                clientId = "analyst",
                                endpointUrl = "https://agent.example.com/hook",
                                actions = setOf(AgentAction.ANALYZE),
                            ),
                        )
                    }
                val run =
                    asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, incident().id, creds.agent.id, "") }
                assertFalse(run.requiresApproval)
                eventually { f.dispatcher.sent.isNotEmpty() }
                val done = asCaller(identity.agentSignIn(creds.agent)) { agentRuns.complete(run.id, true, "Root cause found", "") }
                assertEquals(RunStatus.SUCCEEDED, done.status)
            }

        @Test
        fun `the built-in agent is told not to merge and its patch waits for approval`() =
            suspendTest {
                f.enableLlm()
                f.llm.answer("Opened PR #7")
                val run = asCaller(f.member) { invocation.invoke(AgentAction.PATCH, SubjectKind.INCIDENT, incident().id, null, "") }
                awaitStatus(run.id, RunStatus.AWAITING_APPROVAL)
                val request = f.llm.requests.first()
                assertTrue(request.system.contains("Do not merge or deploy"), request.system)
                val task =
                    request.messages
                        .first()
                        .blocks
                        .first()
                        .toString()
                assertTrue(task.contains("approve"), task)
            }
    }
