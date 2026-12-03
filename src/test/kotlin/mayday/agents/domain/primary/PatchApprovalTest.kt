package mayday.agents.domain.primary

import mayday.agents.domain.primary.Agents
import kotlin.test.Test
import mayday.identity.domain.primary.agentSignIn
import mayday.identity.domain.primary.delegatedSignIn
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.eventually
import mayday.identity.domain.model.Principal
import mayday.incidents.domain.model.NewIncident
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unauthenticated
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import mayday.identity.domain.primary.Identity
import mayday.incidents.domain.primary.Incidents
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.SubjectKind

/** `agents.patch_requires_approval`: a patch from an agent is not done until a person approves it. */
@ComponentTest
class PatchApprovalTest {
    @Autowired private lateinit var agents: Agents
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var agentRuns: AgentRuns
    @Autowired private lateinit var invocation: AgentInvocation
    @Autowired private lateinit var identity: Identity
    @Autowired private lateinit var incidents: Incidents

    private suspend fun incident() = incidents.declare(f.member, NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id)))

    private suspend fun patchAgent() = agents.create(f.admin, AgentInput("Fixer", clientId = "fixer", endpointUrl = "https://agent.example.com/hook", actions = setOf(AgentAction.PATCH)))

    private suspend fun awaitStatus(id: String, status: RunStatus) =
        eventually(message = "run $id did not reach $status") { f.store.runs.get(id)!!.status == status }

    @Test
    fun `a reported patch waits for approval by default and the agent loses its token`() = suspendTest {
        val creds = patchAgent()
        val i = incident()
        val run = invocation.invoke(f.member, AgentAction.PATCH, SubjectKind.INCIDENT, i.key, creds.agent.id, "")
        assertTrue(run.requiresApproval)
        eventually { f.dispatcher.sent.isNotEmpty() }
        val payload = f.dispatcher.sent.single().second
        assertTrue(payload.run.requiresApproval)
        val agent = identity.agentSignIn(creds.agent)

        val waiting = agentRuns.complete(agent, run.id, true, "PR #12 opened", "")
        assertEquals(RunStatus.AWAITING_APPROVAL, waiting.status)
        assertFailsWith<Unauthenticated> { identity.delegatedSignIn(f.memberUser, f.delegations.delegationOf(payload.delegatedToken!!)) }
        assertFailsWith<Conflict> { agentRuns.complete(agent, run.id, true, "merged", "") }
        assertFailsWith<Conflict> { agentRuns.progress(agent, run.id, "merging") }
        assertTrue(incidents.timeline(f.viewer, i.key).any { it.text.contains("PR #12 opened") && it.text.contains("approval") })
    }

    @Test
    fun `only a person with write access approves or rejects a patch`() = suspendTest {
        val creds = patchAgent()
        val run = invocation.invoke(f.member, AgentAction.PATCH, SubjectKind.INCIDENT, incident().key, creds.agent.id, "")
        eventually { f.dispatcher.sent.isNotEmpty() }
        val agent = identity.agentSignIn(creds.agent)
        agentRuns.complete(agent, run.id, true, "PR #12 opened", "")

        assertFailsWith<Forbidden> { agentRuns.approve(agent, run.id) }
        assertFailsWith<Forbidden> { agentRuns.approve(f.viewer, run.id) }
        assertFailsWith<Forbidden> { agentRuns.approve(Principal.system, run.id) }

        val approved = agentRuns.approve(f.lead, run.id)
        assertEquals(RunStatus.SUCCEEDED, approved.status)
        assertEquals(f.teamAdminUser.id, approved.approvedBy?.id)
        assertNotNull(approved.approvedAt)
        assertFailsWith<Conflict> { agentRuns.approve(f.lead, run.id) }
        assertFailsWith<Conflict> { agentRuns.reject(f.lead, run.id, "too late") }
        eventually { f.auditSink.records.any { it.action == "run.approved" && it.target?.id == run.id } }
    }

    @Test
    fun `a rejected patch ends as rejected with the reason`() = suspendTest {
        val creds = patchAgent()
        val i = incident()
        val run = invocation.invoke(f.member, AgentAction.PATCH, SubjectKind.INCIDENT, i.key, creds.agent.id, "")
        eventually { f.dispatcher.sent.isNotEmpty() }
        agentRuns.complete(identity.agentSignIn(creds.agent), run.id, true, "PR #12 opened", "")

        val rejected = agentRuns.reject(f.member, run.id, "Changes the wrong service")
        assertEquals(RunStatus.REJECTED, rejected.status)
        assertTrue(rejected.status.terminal)
        assertTrue(rejected.error.contains("Changes the wrong service"))
        assertTrue(incidents.timeline(f.viewer, i.key).any { it.text.contains("rejected") && it.text.contains("Changes the wrong service") })
        eventually { f.auditSink.records.any { it.action == "run.rejected" && it.target?.id == run.id } }
    }

    @Test
    fun `runs that wait for approval are not reaped as stale`() = suspendTest {
        val creds = patchAgent()
        val run = invocation.invoke(f.member, AgentAction.PATCH, SubjectKind.INCIDENT, incident().key, creds.agent.id, "")
        eventually { f.dispatcher.sent.isNotEmpty() }
        agentRuns.complete(identity.agentSignIn(creds.agent), run.id, true, "PR #12 opened", "")
        agentRuns.reapStale(java.time.Duration.ZERO)
        assertEquals(RunStatus.AWAITING_APPROVAL, agentRuns.run(f.viewer, run.id).status)
    }

    @Test
    fun `with the policy off a reported patch is done at once`() = suspendTest {
        f.policy.set(f.admin, Scope.TEAM, f.team.id, Keys.AGENT_PATCH_APPROVAL, "false", Enforcement.NONE)
        val creds = patchAgent()
        val run = invocation.invoke(f.member, AgentAction.PATCH, SubjectKind.INCIDENT, incident().key, creds.agent.id, "")
        assertFalse(run.requiresApproval)
        eventually { f.dispatcher.sent.isNotEmpty() }
        val done = agentRuns.complete(identity.agentSignIn(creds.agent), run.id, true, "PR #12 merged", "")
        assertEquals(RunStatus.SUCCEEDED, done.status)
    }

    @Test
    fun `the strictest team applies to an incident of many teams`() = suspendTest {
        f.policy.set(f.admin, Scope.TEAM, f.team.id, Keys.AGENT_PATCH_APPROVAL, "false", Enforcement.NONE)
        val creds = patchAgent()
        val i = incidents.declare(f.member, NewIncident("Both", severity = Severity.SEV2, teamIds = listOf(f.team.id, f.other.id)))
        val run = invocation.invoke(f.member, AgentAction.PATCH, SubjectKind.INCIDENT, i.key, creds.agent.id, "")
        assertTrue(run.requiresApproval)
    }

    @Test
    fun `other actions never wait for approval`() = suspendTest {
        val creds = agents.create(f.admin, AgentInput("Analyst", clientId = "analyst", endpointUrl = "https://agent.example.com/hook", actions = setOf(AgentAction.ANALYZE)))
        val run = invocation.invoke(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, incident().key, creds.agent.id, "")
        assertFalse(run.requiresApproval)
        eventually { f.dispatcher.sent.isNotEmpty() }
        val done = agentRuns.complete(identity.agentSignIn(creds.agent), run.id, true, "Root cause found", "")
        assertEquals(RunStatus.SUCCEEDED, done.status)
    }

    @Test
    fun `the built-in agent is told not to merge and its patch waits for approval`() = suspendTest {
        f.enableLlm()
        f.llm.answer("Opened PR #7")
        val run = invocation.invoke(f.member, AgentAction.PATCH, SubjectKind.INCIDENT, incident().key, null, "")
        awaitStatus(run.id, RunStatus.AWAITING_APPROVAL)
        val request = f.llm.requests.first()
        assertTrue(request.system.contains("Do not merge or deploy"), request.system)
        val task = request.messages.first().blocks.first().toString()
        assertTrue(task.contains("approve"), task)
    }
}
