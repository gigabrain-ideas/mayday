package mayday.agents.domain.primary

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import mayday.agents.domain.primary.Agents
import kotlin.test.Test
import mayday.identity.domain.primary.agentSignIn
import mayday.identity.domain.primary.delegatedSignIn
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.model.AlertSignal
import mayday.eventually
import mayday.identity.domain.model.OrgRole
import mayday.identity.domain.model.TokenScope
import mayday.incidents.domain.model.NewIncident
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import mayday.alerting.domain.primary.Alerts
import mayday.identity.domain.primary.Identity
import mayday.incidents.domain.primary.Incidents
import mayday.shared.application.mcp.MaydayTools
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.secondary.ToolCatalog
import mayday.identity.domain.model.Principal
import mayday.incidents.domain.model.IncidentFilter
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Conflict

@ComponentTest
class AgentTest {
    @Autowired private lateinit var agents: Agents
    @Autowired private lateinit var f: Fixture
    @Autowired private lateinit var agentRuns: AgentRuns
    @Autowired private lateinit var invocation: AgentInvocation
    @Autowired private lateinit var alerts: Alerts
    @Autowired private lateinit var identity: Identity
    @Autowired private lateinit var incidents: Incidents
    @Autowired private lateinit var maydayTools: MaydayTools
    @Autowired private lateinit var tools: ToolCatalog

    private suspend fun incident() = incidents.declare(f.member, NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id)))

    @Test
    fun `without an LLM provider the built-in agent is not available`() = suspendTest {
        val i = incident()
        assertFailsWith<Unavailable> { invocation.invoke(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "") }
    }

    @Test
    fun `manual analysis runs on behalf of the person who pressed the button`() = suspendTest {
        f.enableLlm()
        val i = incident()
        f.llm.toolCall("add_timeline_entry", buildJsonObject { put("ref", i.key); put("text", "Found errors in logs") })
        f.llm.answer("Summary: the pool is exhausted.")
        val run = invocation.invoke(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "Focus on the database")
        val done = f.awaitRun(run.id)
        assertEquals(RunStatus.SUCCEEDED, done.status, done.error)
        assertEquals(f.memberUser.id, done.onBehalfOf)
        val entries = incidents.timeline(f.viewer, i.key)
        val toolEntry = entries.first { it.text == "Found errors in logs" }
        assertEquals(ActorKind.AGENT, toolEntry.actor.kind)
        assertEquals(f.memberUser.id, toolEntry.actor.onBehalfOf)
        assertTrue(entries.any { it.text.startsWith("Summary: the pool") })
        assertTrue(f.llm.requests.first().messages.first().blocks.first().toString().contains("Focus on the database"))
    }

    @Test
    fun `agents cannot do more than the delegating user`() = suspendTest {
        f.enableLlm()
        val i = incident()
        f.llm.toolCall("set_setting", buildJsonObject { put("scope", "ORG"); put("key", Keys.MCP_WRITE); put("value", "true") })
        f.llm.answer("tried")
        val done = f.awaitRun(invocation.invoke(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "").id)
        assertEquals("false", f.policy.effective(emptyList())[Keys.MCP_WRITE])
        assertTrue(f.llm.requests.first().tools.none { it.name == "set_setting" })
        assertEquals(RunStatus.SUCCEEDED, done.status)
    }

    @Test
    fun `the built-in agent on an automatic run cannot declare incidents`() = suspendTest {
        f.enableLlm()
        f.llm.toolCall("create_incident", buildJsonObject { put("title", "Another problem"); put("severity", "SEV2"); put("teams", JsonArray(listOf(JsonPrimitive("checkout")))) })
        f.llm.answer("tried")
        alerts.ingest(f.member, AlertSignal("Errors", Severity.SEV2, "checkout"))
        eventually { agentRuns.recentRuns(f.viewer, 10).any { it.agentId == INTERNAL_AGENT_ID && it.status.terminal } }
        val run = agentRuns.recentRuns(f.viewer, 10).single { it.agentId == INTERNAL_AGENT_ID }
        assertNull(run.onBehalfOf)
        assertTrue(f.llm.requests.first().tools.none { it.name == "create_incident" }, "the tool is not offered")
        assertTrue(incidents.list(f.admin, IncidentFilter(), null, 100).items.none { it.title == "Another problem" })
    }

    @Test
    fun `the built-in agent declares incidents only on behalf of a person`() = suspendTest {
        val teams = buildJsonObject { put("title", "Another problem"); put("severity", "SEV2"); put("teams", JsonArray(listOf(JsonPrimitive("checkout")))) }
        val alone = Principal(Actor(ActorKind.AGENT, INTERNAL_AGENT_ID, "Mayday agent"), null, OrgRole.MEMBER, setOf(TokenScope.READ, TokenScope.WRITE), "run-1")
        assertTrue(tools.tools(alone, true).none { it.name == "create_incident" })
        val refused = tools.call(alone, "create_incident", teams, true)
        assertTrue(refused.isError)
        assertEquals("not_found", refused.code, "a hidden tool cannot be called")
        assertTrue(incidents.list(f.admin, IncidentFilter(), null, 100).items.isEmpty())
        val forPerson = Principal(Actor(ActorKind.AGENT, INTERNAL_AGENT_ID, "Mayday agent", onBehalfOf = f.memberUser.id), f.memberUser, OrgRole.MEMBER, Principal.DELEGATED, "run-2")
        assertTrue(tools.tools(forPerson, true).any { it.name == "create_incident" })
        assertFalse(tools.call(forPerson, "create_incident", teams, true).isError)
        assertEquals("forbidden", maydayTools.call(alone, "create_incident", teams, true).code, "the tool refuses even when called directly")
    }

    @Test
    fun `external agents keep the tool to declare incidents`() = suspendTest {
        val creds = agents.create(f.admin, AgentInput("Watcher", clientId = "watcher", delivery = Delivery.PULL, role = OrgRole.MEMBER))
        val external = identity.agentSignIn(creds.agent)
        f.policy.set(f.admin, Scope.ORG, "org", Keys.MCP_WRITE, "true", Enforcement.NONE)
        assertTrue(tools.tools(external, false).any { it.name == "create_incident" })
        val out = tools.call(external, "create_incident",
            buildJsonObject { put("title", "Disk is full"); put("severity", "SEV3"); put("teams", JsonArray(listOf(JsonPrimitive("checkout")))) }, false)
        assertFalse(out.isError, out.content)
    }

    @Test
    fun `viewers cannot start agents`() = suspendTest {
        f.enableLlm()
        val i = incident()
        assertFailsWith<Forbidden> { invocation.invoke(f.viewer, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "") }
    }

    @Test
    fun `push agents receive a delegated token that acts as the user`() = suspendTest {
        val creds = agents.create(f.admin, AgentInput("Fixer", clientId = "fixer", endpointUrl = "https://agent.example.com/hook", actions = setOf(AgentAction.PATCH)))
        val i = incident()
        val run = invocation.invoke(f.member, AgentAction.PATCH, SubjectKind.INCIDENT, i.key, creds.agent.id, "")
        eventually { f.dispatcher.sent.isNotEmpty() }
        val payload = f.dispatcher.sent.single().second
        assertEquals(run.id, payload.run.id)
        assertEquals("http://mayday.test/mcp", payload.mcpUrl)
        val p = identity.delegatedSignIn(f.memberUser, f.delegations.delegationOf(payload.delegatedToken!!))
        assertEquals(f.memberUser.id, p.user!!.id)
        assertEquals(run.id, p.runId)
        agentRuns.complete(identity.agentSignIn(creds.agent), run.id, true, "PR #12 opened", "")
        assertEquals(RunStatus.AWAITING_APPROVAL, agentRuns.run(f.viewer, run.id).status)
        assertEquals(RunStatus.SUCCEEDED, agentRuns.approve(f.member, run.id).status)
    }

    @Test
    fun `failed deliveries mark the run as failed`() = suspendTest {
        f.dispatcher.fail = true
        val creds = agents.create(f.admin, AgentInput("Down", clientId = "down", endpointUrl = "https://agent.example.com/hook", actions = setOf(AgentAction.ANALYZE)))
        val run = invocation.invoke(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, incident().key, creds.agent.id, "")
        assertEquals(RunStatus.FAILED, f.awaitRun(run.id).status)
    }

    @Test
    fun `pull agents claim queued runs and only the owner completes them`() = suspendTest {
        val a = agents.create(f.admin, AgentInput("Puller", clientId = "puller", delivery = Delivery.PULL, actions = setOf(AgentAction.RUNBOOK)))
        val b = agents.create(f.admin, AgentInput("Other", clientId = "other", delivery = Delivery.PULL, actions = setOf(AgentAction.RUNBOOK)))
        val run = invocation.invoke(f.member, AgentAction.RUNBOOK, SubjectKind.INCIDENT, incident().key, a.agent.id, "")
        val pa = identity.agentSignIn(a.agent)
        val pb = identity.agentSignIn(b.agent)
        assertTrue(agentRuns.claim(pb, 5).isEmpty())
        val claimed = agentRuns.claim(pa, 5).single()
        assertEquals(run.id, claimed.run.id)
        assertNotNull(claimed.delegatedToken)
        assertFailsWith<Forbidden> { agentRuns.complete(pb, run.id, true, "x", "") }
        agentRuns.complete(pa, run.id, true, "Runbook saved", "")
        assertFailsWith<Conflict> { agentRuns.complete(pa, run.id, true, "again", "") }
    }

    @Test
    fun `alerts trigger automatic analysis only when policy allows`() = suspendTest {
        val creds = agents.create(f.admin, AgentInput("Auto", clientId = "auto", delivery = Delivery.PULL, actions = setOf(AgentAction.ANALYZE, AgentAction.REMEDIATE),
            triggers = listOf(AgentTrigger(minSeverity = Severity.SEV3, action = AgentAction.ANALYZE), AgentTrigger(minSeverity = Severity.SEV3, action = AgentAction.REMEDIATE))))
        alerts.ingest(f.member, AlertSignal("Errors", Severity.SEV2, "checkout"))
        eventually { agentRuns.recentRuns(f.viewer, 10).any { it.agentId == creds.agent.id } }
        delay(100)
        val runs = agentRuns.recentRuns(f.viewer, 10).filter { it.agentId == creds.agent.id }
        assertEquals(listOf(AgentAction.ANALYZE), runs.map { it.action }, "remediation is off by default")
        assertNull(runs.single().onBehalfOf)
        f.policy.set(f.admin, Scope.ORG, "org", Keys.AGENT_AUTO_ANALYSIS, "false", Enforcement.NONE)
        alerts.ingest(f.member, AlertSignal("Other errors", Severity.SEV2, "checkout"))
        delay(200)
        assertEquals(1, agentRuns.recentRuns(f.viewer, 10).count { it.agentId == creds.agent.id })
    }

    @Test
    fun `postmortem and runbook generation write through the tools`() = suspendTest {
        f.enableLlm()
        val i = incident()
        f.llm.toolCall("set_postmortem", buildJsonObject { put("ref", i.key); put("summary", "Pool exhausted"); put("rootCause", "Config change") })
        f.llm.answer("Postmortem drafted.")
        f.awaitRun(invocation.invoke(f.member, AgentAction.POSTMORTEM, SubjectKind.INCIDENT, i.key, null, "").id)
        assertEquals("Pool exhausted", incidents.get(f.viewer, i.key).postmortem!!.summary)
        f.llm.toolCall("save_runbook", buildJsonObject { put("ref", i.key); put("title", "Restore pool"); put("body", "1. Open the dashboard.") })
        f.llm.answer("Runbook saved.")
        f.awaitRun(invocation.invoke(f.member, AgentAction.RUNBOOK, SubjectKind.INCIDENT, i.key, null, "").id)
        assertEquals("Restore pool", incidents.get(f.viewer, i.key).runbook!!.title)
        assertTrue(f.llm.requests.last().system.contains("ASD-STE100"))
    }
}
