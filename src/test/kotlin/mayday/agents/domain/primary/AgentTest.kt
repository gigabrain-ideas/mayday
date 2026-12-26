package mayday.agents.domain.primary

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.primary.Agents
import mayday.agents.domain.primary.RunQueries
import mayday.agents.domain.secondary.ToolCatalog
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.primary.Alerts
import mayday.eventually
import mayday.history.domain.model.Subject
import mayday.history.domain.primary.History
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.agentSignIn
import mayday.organization.domain.primary.delegatedSignIn
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.runbooks.domain.model.RunbookStatus
import mayday.runbooks.domain.primary.RunbookQueries
import mayday.shared.application.mcp.MaydayTools
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.shared.domain.secondary.inmemory.TestClock
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ComponentTest
class AgentTest
    @Autowired
    constructor(
        private val agents: Agents,
        private val f: Fixture,
        private val history: History,
        private val agentRuns: AgentRuns,
        private val agentRunsQ: RunQueries,
        private val invocation: AgentInvocation,
        private val alerts: Alerts,
        private val identity: Identity,
        private val incidents: Incidents,
        private val incidentsQ: IncidentQueries,
        private val runbookQueries: RunbookQueries,
        private val maydayTools: MaydayTools,
        private val tools: ToolCatalog,
        private val clock: TestClock,
    ) {
        private suspend fun puller(
            enabled: Boolean = true,
            triggers: List<AgentTrigger> = emptyList(),
        ) = asCaller(f.admin) {
            agents.create(
                AgentInput("Puller", clientId = "puller", delivery = Delivery.PULL, enabled = enabled, triggers = triggers),
            )
        }.agent

        private suspend fun incident() =
            asCaller(f.member) {
                incidents.declare(NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
            }

        @Test
        fun `without an LLM provider the built-in agent is not available`() =
            suspendTest {
                val i = incident()
                assertFailsWith<Unavailable> {
                    asCaller(
                        f.member,
                    ) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, null, "") }
                }
            }

        @Test
        fun `manual analysis runs on behalf of the person who pressed the button`() =
            suspendTest {
                f.enableLlm()
                val i = incident()
                f.llm.toolCall(
                    "add_timeline_entry",
                    buildJsonObject {
                        put("ref", i.key)
                        put("text", "Found errors in logs")
                    },
                )
                f.llm.answer("Summary: the pool is exhausted.")
                val run =
                    asCaller(
                        f.member,
                    ) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, null, "Focus on the database") }
                val done = f.awaitRun(run.id)
                assertEquals(RunStatus.SUCCEEDED, done.status, done.error)
                assertEquals(f.memberUser.id, done.onBehalfOf)
                val entries = asCaller(f.viewer) { history.list(Subject.incident(i.id)) }
                val toolEntry = entries.first { it.text == "Found errors in logs" }
                assertEquals(ActorKind.AGENT, toolEntry.actor.kind)
                assertEquals(f.memberUser.id, toolEntry.actor.onBehalfOf)
                assertTrue(entries.any { it.text.startsWith("Summary: the pool") })
                assertTrue(
                    f.llm.requests
                        .first()
                        .messages
                        .first()
                        .blocks
                        .first()
                        .toString()
                        .contains("Focus on the database"),
                )
            }

        @Test
        fun `agents cannot do more than the delegating user`() =
            suspendTest {
                f.enableLlm()
                val i = incident()
                f.llm.toolCall(
                    "set_setting",
                    buildJsonObject {
                        put("scope", "ORG")
                        put("key", Keys.MCP_WRITE)
                        put("value", "true")
                    },
                )
                f.llm.answer("tried")
                val done =
                    f.awaitRun(
                        asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, null, "") }.id,
                    )
                assertEquals("false", f.policy.effective(emptyList())[Keys.MCP_WRITE])
                assertTrue(
                    f.llm.requests
                        .first()
                        .tools
                        .none { it.name == "set_setting" },
                )
                assertEquals(RunStatus.SUCCEEDED, done.status)
            }

        @Test
        fun `the built-in agent on an automatic run cannot declare incidents`() =
            suspendTest {
                f.enableLlm()
                f.llm.toolCall(
                    "create_incident",
                    buildJsonObject {
                        put("title", "Another problem")
                        put("severity", "SEV2")
                        put("teams", JsonArray(listOf(JsonPrimitive(f.team.id.toString()))))
                    },
                )
                f.llm.answer("tried")
                asCaller(f.member) { alerts.ingest(AlertSignal("Errors", Severity.SEV2, listOf("checkout"))) }
                eventually {
                    asCaller(
                        f.viewer,
                    ) { agentRunsQ.recentRuns(10) }.any { it.agentId == INTERNAL_AGENT_ID && it.status.terminal }
                }
                val run = asCaller(f.viewer) { agentRunsQ.recentRuns(10) }.single { it.agentId == INTERNAL_AGENT_ID }
                assertNull(run.onBehalfOf)
                assertTrue(
                    f.llm.requests
                        .first()
                        .tools
                        .none { it.name == "create_incident" },
                    "the tool is not offered",
                )
                assertTrue(asCaller(f.admin) { incidentsQ.list(IncidentFilter(), null, 100) }.items.none { it.title == "Another problem" })
            }

        @Test
        fun `the built-in agent declares incidents only on behalf of a person`() =
            suspendTest {
                val teams =
                    buildJsonObject {
                        put("title", "Another problem")
                        put("severity", "SEV2")
                        put("teams", JsonArray(listOf(JsonPrimitive(f.team.id.toString()))))
                    }
                val alone =
                    Principal(
                        Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent"),
                        null,
                        OrgRole.MEMBER,
                        setOf(TokenScope.READ, TokenScope.WRITE),
                        Ids.new(),
                    )
                assertTrue(tools.tools(alone, true).none { it.name == "create_incident" })
                val refused = tools.call(alone, "create_incident", teams, true)
                assertTrue(refused.isError)
                assertEquals("not_found", refused.code, "a hidden tool cannot be called")
                assertFailsWith<Forbidden> {
                    asCaller(alone) {
                        incidents.declare(NewIncident("Another problem", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
                    }
                }
                assertTrue(asCaller(f.admin) { incidentsQ.list(IncidentFilter(), null, 100) }.items.isEmpty())
                val forPerson =
                    Principal(
                        Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent", onBehalfOf = f.memberUser.id),
                        f.memberUser,
                        OrgRole.MEMBER,
                        Principal.DELEGATED,
                        Ids.new(),
                    )
                assertTrue(tools.tools(forPerson, true).any { it.name == "create_incident" })
                assertFalse(tools.call(forPerson, "create_incident", teams, true).isError)
                assertEquals(
                    "forbidden",
                    maydayTools.call(alone, "create_incident", teams, true).code,
                    "the tool refuses even when called directly",
                )
            }

        @Test
        fun `external agents keep the tool to declare incidents`() =
            suspendTest {
                val creds =
                    asCaller(
                        f.admin,
                    ) { agents.create(AgentInput("Watcher", clientId = "watcher", delivery = Delivery.PULL, role = OrgRole.MEMBER)) }
                val external = identity.agentSignIn(creds.agent)
                asCaller(f.admin) { f.policy.set(Scope.ORG, null, Keys.MCP_WRITE, "true", Enforcement.NONE) }
                assertTrue(tools.tools(external, false).any { it.name == "create_incident" })
                val out =
                    tools.call(
                        external,
                        "create_incident",
                        buildJsonObject {
                            put("title", "Disk is full")
                            put("severity", "SEV3")
                            put("teams", JsonArray(listOf(JsonPrimitive(f.team.id.toString()))))
                        },
                        false,
                    )
                assertFalse(out.isError, out.content)
            }

        @Test
        fun `viewers cannot start agents`() =
            suspendTest {
                f.enableLlm()
                val i = incident()
                assertFailsWith<Forbidden> {
                    asCaller(
                        f.viewer,
                    ) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, null, "") }
                }
            }

        @Test
        fun `push agents receive a delegated token that acts as the user`() =
            suspendTest {
                val creds =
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
                val i = incident()
                val run = asCaller(f.member) { invocation.invoke(AgentAction.PATCH, SubjectKind.INCIDENT, i.id, creds.agent.id, "") }
                eventually { f.dispatcher.sent.isNotEmpty() }
                val payload =
                    f.dispatcher.sent
                        .single()
                        .second
                assertEquals(run.id, payload.run.id)
                assertEquals("http://mayday.test/mcp", payload.mcpUrl)
                val p = identity.delegatedSignIn(f.memberUser, f.delegations.delegationOf(payload.delegatedToken!!))
                assertEquals(f.memberUser.id, p.user!!.id)
                assertEquals(run.id, p.runId)
                asCaller(identity.agentSignIn(creds.agent)) { agentRuns.complete(run.id, true, "PR #12 opened", "") }
                assertEquals(RunStatus.AWAITING_APPROVAL, asCaller(f.viewer) { agentRunsQ.run(run.id) }.status)
                assertEquals(RunStatus.SUCCEEDED, asCaller(f.member) { agentRuns.approve(run.id) }.status)
            }

        @Test
        fun `failed deliveries mark the run as failed`() =
            suspendTest {
                f.dispatcher.fail = true
                val creds =
                    asCaller(f.admin) {
                        agents.create(
                            AgentInput(
                                "Down",
                                clientId = "down",
                                endpointUrl = "https://agent.example.com/hook",
                                actions = setOf(AgentAction.ANALYZE),
                            ),
                        )
                    }
                val run =
                    asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, incident().id, creds.agent.id, "") }
                assertEquals(RunStatus.FAILED, f.awaitRun(run.id).status)
            }

        @Test
        fun `alerts trigger automatic analysis only when policy allows`() =
            suspendTest {
                val creds =
                    asCaller(f.admin) {
                        agents.create(
                            AgentInput(
                                "Auto",
                                clientId = "auto",
                                delivery = Delivery.PULL,
                                actions = setOf(AgentAction.ANALYZE, AgentAction.REMEDIATE),
                                triggers =
                                    listOf(
                                        AgentTrigger(minSeverity = Severity.SEV3, action = AgentAction.ANALYZE),
                                        AgentTrigger(minSeverity = Severity.SEV3, action = AgentAction.REMEDIATE),
                                    ),
                            ),
                        )
                    }
                asCaller(f.member) { alerts.ingest(AlertSignal("Errors", Severity.SEV2, listOf("checkout"))) }
                eventually { asCaller(f.viewer) { agentRunsQ.recentRuns(10) }.any { it.agentId == creds.agent.id } }
                f.awaitBackground()
                val runs = asCaller(f.viewer) { agentRunsQ.recentRuns(10) }.filter { it.agentId == creds.agent.id }
                assertEquals(listOf(AgentAction.ANALYZE), runs.map { it.action }, "remediation is off by default")
                assertNull(runs.single().onBehalfOf)
                asCaller(f.admin) { f.policy.set(Scope.ORG, null, Keys.AGENT_AUTO_ANALYSIS, "false", Enforcement.NONE) }
                asCaller(f.member) { alerts.ingest(AlertSignal("Other errors", Severity.SEV2, listOf("checkout"))) }
                f.awaitBackground()
                assertEquals(1, asCaller(f.viewer) { agentRunsQ.recentRuns(10) }.count { it.agentId == creds.agent.id })
            }

        @Test
        fun `the postmortem and the runbook draft write through the tools`() =
            suspendTest {
                f.enableLlm()
                val i = incident()
                f.llm.toolCall(
                    "set_postmortem",
                    buildJsonObject {
                        put("ref", i.key)
                        put("summary", "Pool exhausted")
                        put("rootCause", "Config change")
                    },
                )
                f.llm.answer("Postmortem drafted.")
                f.awaitRun(asCaller(f.member) { invocation.invoke(AgentAction.POSTMORTEM, SubjectKind.INCIDENT, i.id, null, "") }.id)
                assertEquals("Pool exhausted", asCaller(f.viewer) { incidentsQ.get(i.id) }.postmortem!!.summary)
                f.llm.toolCall(
                    "draft_runbook",
                    buildJsonObject {
                        put("team", f.team.id.toString())
                        put("title", "Restore pool")
                        put("body", "1. Open the dashboard.")
                        put("source", "prometheus")
                    },
                )
                f.llm.answer("Runbook drafted.")
                f.awaitRun(asCaller(f.member) { invocation.invoke(AgentAction.RUNBOOK, SubjectKind.INCIDENT, i.id, null, "") }.id)
                val draft = asCaller(f.viewer) { runbookQueries.list(f.team.id) }.single { it.title == "Restore pool" }
                assertEquals(RunbookStatus.DRAFT, draft.status)
                assertTrue(
                    f.llm.requests
                        .last()
                        .system
                        .contains("ASD-STE100"),
                )
            }

        @Test
        fun `an agent that acts for a person cannot start another agent`() =
            suspendTest {
                val agent = puller()
                val forPerson =
                    Principal(
                        Actor.Agent(Ids.new(), "Fixer", onBehalfOf = f.memberUser.id),
                        f.memberUser,
                        OrgRole.MEMBER,
                        Principal.DELEGATED,
                        Ids.new(),
                    )
                val i = incident()
                assertFailsWith<Forbidden> {
                    asCaller(
                        forPerson,
                    ) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, agent.id, "") }
                }
                assertTrue(asCaller(f.viewer) { agentRunsQ.recentRuns(10) }.none { it.agentId == agent.id })
            }

        @Test
        fun `an administrator disables an agent and nobody can start it`() =
            suspendTest {
                val agent = puller(enabled = false)
                val i = incident()
                assertFailsWith<Conflict> {
                    asCaller(
                        f.member,
                    ) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, agent.id, "") }
                }
            }

        @Test
        fun `a trigger fires only for its teams and from its severity`() =
            suspendTest {
                val agent = puller(triggers = listOf(AgentTrigger(minSeverity = Severity.SEV2, teamIds = listOf(f.team.id))))
                asCaller(f.member) { alerts.ingest(AlertSignal("Minor", Severity.SEV3, listOf("checkout"))) }
                asCaller(f.member) { alerts.ingest(AlertSignal("Other team", Severity.SEV1, listOf("sre"))) }
                asCaller(f.member) { alerts.ingest(AlertSignal("Major", Severity.SEV2, listOf("checkout"))) }
                eventually { asCaller(f.viewer) { agentRunsQ.recentRuns(10) }.any { it.agentId == agent.id } }
                f.awaitBackground()
                assertEquals(
                    1,
                    asCaller(f.viewer) { agentRunsQ.recentRuns(10) }.count { it.agentId == agent.id },
                    "only the major alert of the team starts a run",
                )
            }

        @Test
        fun `a minor alert starts no agent, and the same alert starts the agent once when it becomes major and then critical`() =
            suspendTest {
                val agent = puller(triggers = listOf(AgentTrigger(minSeverity = Severity.SEV2)))

                suspend fun runsAfter(severity: Severity): Int {
                    asCaller(f.member) { alerts.ingest(AlertSignal("Errors", severity, listOf("checkout"), fingerprint = "errors")) }
                    f.awaitBackground()
                    return asCaller(f.viewer) { agentRunsQ.recentRuns(10) }.count { it.agentId == agent.id }
                }
                assertEquals(0, runsAfter(Severity.SEV4))
                assertEquals(1, runsAfter(Severity.SEV2))
                assertEquals(1, runsAfter(Severity.SEV1))
            }

        @Test
        fun `the built-in agent that keeps calling tools stops after 24 steps and says so`() =
            suspendTest {
                f.enableLlm()
                repeat(30) { f.llm.toolCall("no_such_tool", buildJsonObject {}) }
                val run = asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, incident().id, null, "") }
                val done = f.awaitRun(run.id)
                assertEquals(24, f.llm.requests.size)
                assertEquals("Stopped after 24 steps.", done.output)
            }

        @Test
        fun `a run that reports nothing in time fails and a new run goes on`() =
            suspendTest {
                val agent = puller()
                val old = asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, incident().id, agent.id, "") }
                clock.advance(Duration.ofMinutes(31))
                val fresh = asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, incident().id, agent.id, "") }
                agentRuns.reapStale(Duration.ofMinutes(30))
                assertEquals(RunStatus.FAILED, asCaller(f.viewer) { agentRunsQ.run(old.id) }.status)
                assertEquals(RunStatus.QUEUED, asCaller(f.viewer) { agentRunsQ.run(fresh.id) }.status)
            }

        @Test
        fun `a viewer sees the agents that can analyze and an integration that only sends alerts does not`() =
            suspendTest {
                f.enableLlm()
                assertEquals(listOf(INTERNAL_AGENT_ID), asCaller(f.viewer) { f.agents.eligible(AgentAction.ANALYZE) }.map { it.id })
                assertFailsWith<Forbidden> { asCaller(Principal.integration("grafana")) { f.agents.eligible(AgentAction.ANALYZE) } }
            }
    }
