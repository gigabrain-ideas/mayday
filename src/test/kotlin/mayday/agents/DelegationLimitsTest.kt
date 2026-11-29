package mayday.agents

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import mayday.ComponentTest
import mayday.Fixture
import mayday.eventually
import mayday.identity.TokenScope
import mayday.incidents.NewIncident
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unauthenticated
import mayday.suspendTest

/** Delegated tokens give the agent only what the run needs, and only while the run is active. */
@ComponentTest
class DelegationLimitsTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService

    private suspend fun patchRunBy(person: mayday.identity.Principal): Triple<String, String, String> {
        val creds = agents.create(f.admin, AgentInput("Fixer", endpointUrl = "https://agent.example.com/hook", actions = setOf(AgentAction.PATCH)))
        val i = incidents.declare(f.member, NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
        val run = agents.trigger(person, AgentAction.PATCH, SubjectKind.INCIDENT, i.key, creds.agent.id, "")
        eventually { f.dispatcher.sent.isNotEmpty() }
        return Triple(run.id, f.dispatcher.sent.single().second.delegatedToken!!, creds.token!!.secret)
    }

    @Test
    fun `a run started by an administrator does not give the agent the admin scope`() = suspendTest {
        val (_, delegated, _) = patchRunBy(f.admin)
        val p = identity.authenticate(delegated)
        assertTrue(p.scopes.all { it == TokenScope.READ || it == TokenScope.WRITE }, "delegated scopes: ${p.scopes}")
        assertFailsWith<Forbidden> { f.policy.set(p, Scope.ORG, "org", Keys.MCP_WRITE, "true", Enforcement.NONE) }
    }

    @Test
    fun `the delegated token stops working when its run is finished`() = suspendTest {
        val (runId, delegated, agentSecret) = patchRunBy(f.member)
        identity.authenticate(delegated)
        agents.complete(identity.authenticate(agentSecret), runId, true, "PR opened", "")
        assertFailsWith<Unauthenticated> { identity.authenticate(delegated) }
    }
}
