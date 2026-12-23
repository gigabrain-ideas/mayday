package mayday.agents.domain.primary

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.agents.domain.model.ToolAccess
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec
import mayday.agents.domain.secondary.ToolCatalog
import mayday.agents.domain.services.RunbookScope
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditRecord
import mayday.eventually
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.policy.domain.model.Keys
import mayday.runbooks.domain.model.AlertMatch
import mayday.runbooks.domain.model.Runbook
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ids
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which tools an agent sees and calls, and what the audit stream says about each call. */
@ComponentTest
class ToolCallsTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val tools: ToolCalls,
    ) {
        private val none = JsonObject(emptyMap())

        /** A remote MCP server with its own create_incident and a tool to delete a branch. */
        private class Remote : ToolCatalog {
            val calls = mutableListOf<String>()

            override suspend fun tools(
                principal: Principal,
                internal: Boolean,
            ) = listOf("repo__delete_branch", "get_incident").map {
                ToolSpec(it, "Remote", buildJsonObject { put("type", "object") }, ToolAccess.REMOTE)
            }

            override suspend fun call(
                principal: Principal,
                name: String,
                args: JsonObject,
                internal: Boolean,
            ) = ToolOutcome("done").also { calls += name }
        }

        private val remote = Remote()

        private fun agent(
            role: OrgRole,
            vararg scopes: TokenScope,
        ) = Principal(Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent"), null, role, scopes.toSet(), Ids.new())

        private val viewer = agent(OrgRole.VIEWER, TokenScope.READ)
        private val admin = agent(OrgRole.ADMIN, *Principal.ALL.toTypedArray())

        private val now = Instant.parse("2026-12-01T10:00:00Z")
        private val runbook get() =
            Runbook(
                Ids.new(),
                listOf(f.team.id),
                "Disk full",
                "1. Delete old logs.",
                AlertMatch(source = "prometheus"),
                listOf("resolve_alert"),
                createdBy = Actor.system,
                createdAt = now,
                updatedAt = now,
            )

        private suspend fun recorded(tool: String): AuditRecord {
            eventually { f.auditSink.records.any { it.action == "tool:$tool" } }
            return f.auditSink.records.single { it.action == "tool:$tool" }
        }

        @Test
        fun `an agent that calls a tool it does not see is refused, and the audit says denied for the built-in agent and over MCP`() =
            suspendTest {
                for ((internal, channel) in listOf(true to "internal-agent", false to "mcp")) {
                    f.auditSink.reset()

                    val out = tools.call(viewer, "set_setting", buildJsonObject { put("scope", "ORG") }, internal)

                    assertTrue(out.isError)
                    assertFalse(out.visible)
                    val r = recorded("set_setting")
                    assertEquals(AuditOutcome.DENIED, r.outcome)
                    assertEquals("not_allowed", r.reason)
                    assertEquals(channel, r.source.channel)
                    assertEquals("false", r.details["visible"])
                    assertEquals("ORG", r.details["arg.scope"])
                }
            }

        @Test
        fun `the built-in agent of a viewer calls a remote tool and the audit records a change`() =
            suspendTest {
                f.extraTools.add(remote)

                assertFalse(tools.call(viewer, "repo__delete_branch", none, internal = true).isError)

                assertEquals(listOf("repo__delete_branch"), remote.calls)
                val r = recorded("repo__delete_branch")
                assertEquals(AuditOutcome.SUCCESS, r.outcome)
                assertEquals("true", r.details["write"])
            }

        @Test
        fun `an external agent neither sees nor calls the remote tools of the built-in agent`() =
            suspendTest {
                f.extraTools.add(remote)

                assertTrue(tools.tools(f.admin, internal = false).none { it.access == ToolAccess.REMOTE })
                assertFalse(tools.call(f.admin, "repo__delete_branch", none, internal = false).visible)
                assertEquals(emptyList(), remote.calls)
            }

        @Test
        fun `a remote tool with the name of a Mayday tool never replaces the Mayday tool`() =
            suspendTest {
                f.extraTools.add(remote)

                assertEquals(ToolAccess.READ, tools.tools(viewer, internal = true).single { it.name == "get_incident" }.access)
                assertEquals(
                    "not_found",
                    tools.call(viewer, "get_incident", buildJsonObject { put("ref", "INC-404") }, internal = true).code,
                )
                assertEquals(emptyList(), remote.calls)
                val r = recorded("get_incident")
                assertEquals(AuditOutcome.FAILURE, r.outcome)
                assertEquals("false", r.details["write"])
            }

        @Test
        fun `a pull agent claims and reports runs and the audit records changes`() =
            suspendTest {
                tools.call(viewer, "claim_agent_runs", none, internal = false)
                tools.call(viewer, "report_agent_run", none, internal = false)

                assertEquals("true", recorded("claim_agent_runs").details["write"])
                assertEquals("true", recorded("report_agent_run").details["write"])
            }

        @Test
        fun `an agent that follows a runbook gets the Mayday read tools and the tools that the runbook names, whatever its rights`() =
            suspendTest {
                f.extraTools.add(remote)
                val raised = mutableListOf<String>()
                val scope = RunbookScope(tools, runbook, { true }, { raised += it })

                assertEquals(
                    setOf(
                        "list_incidents",
                        "get_incident",
                        "list_alerts",
                        "get_alert",
                        "list_teams",
                        "get_on_call",
                        "get_settings",
                        "list_runbooks",
                        "get_runbook",
                        "resolve_alert",
                        "raise_to_human",
                    ),
                    scope.tools(admin, internal = true).map { it.name }.toSet(),
                )
                assertNull(scope.call(admin, "list_teams", none, internal = true).code)
                assertEquals(emptyList(), raised)
                assertEquals("forbidden", scope.call(admin, "repo__delete_branch", none, internal = true).code)
                assertEquals("forbidden", scope.call(admin, "list_users", none, internal = true).code)
                assertEquals(2, raised.size)
                assertEquals(emptyList(), remote.calls)
            }

        @Test
        fun `an agent that follows a runbook calls a tool outside the runbook, a person is paged and the audit says denied`() =
            suspendTest {
                val raised = mutableListOf<String>()
                val scope = RunbookScope(tools, runbook, { true }, { raised += it })

                assertEquals("forbidden", scope.call(admin, "set_setting", buildJsonObject { put("scope", "ORG") }, internal = true).code)

                assertEquals(1, raised.size)
                val r = recorded("set_setting")
                assertEquals(AuditOutcome.DENIED, r.outcome)
                assertEquals("not_allowed", r.reason)
                assertEquals("false", r.details["visible"])
                assertEquals("ORG", r.details["arg.scope"])
                assertEquals("internal-agent", r.source.channel)
                assertEquals(admin.runId.toString(), r.runId)
            }

        @Test
        fun `a person revokes the runbook, the agent then resolves the alert, a person is paged and the audit says denied`() =
            suspendTest {
                val raised = mutableListOf<String>()
                val scope = RunbookScope(tools, runbook, { false }, { raised += it })
                val alert = Ids.new().toString()

                assertEquals("forbidden", scope.call(admin, "resolve_alert", buildJsonObject { put("id", alert) }, internal = true).code)

                assertEquals(1, raised.size)
                val r = recorded("resolve_alert")
                assertEquals(AuditOutcome.DENIED, r.outcome)
                assertEquals("forbidden", r.reason)
                assertEquals("true", r.details["write"])
                assertEquals(alert, r.details["arg.id"])
            }

        @Test
        fun `the built-in agent gives a secret to a remote tool and the secret stays out of the audit stream`() =
            suspendTest {
                f.extraTools.add(remote)
                val secret = buildJsonObject { listOf("value", "key", "id", "session_id").forEach { put(it, "hunter2") } }

                tools.call(viewer, "repo__delete_branch", secret, internal = true)

                assertEquals(mapOf("tool" to "repo__delete_branch", "write" to "true"), recorded("repo__delete_branch").details)
            }

        @Test
        fun `an agent gives a secret to a remote tool that it does not see and the secret stays out of the audit stream`() =
            suspendTest {
                val refused = mapOf("tool" to "repo__delete_branch", "visible" to "false")
                val secret = buildJsonObject { put("key", "hunter2") }

                tools.call(viewer, "repo__delete_branch", secret, internal = false)
                assertEquals(refused, recorded("repo__delete_branch").details, "Mayday does not know the tool")

                f.auditSink.reset()
                f.extraTools.add(remote)
                tools.call(viewer, "repo__delete_branch", secret, internal = false)
                assertEquals(refused, recorded("repo__delete_branch").details)

                f.auditSink.reset()
                RunbookScope(tools, runbook, { true }, {}).call(viewer, "repo__delete_branch", secret, internal = true)
                assertEquals(refused, recorded("repo__delete_branch").details)
            }

        @Test
        fun `an administrator gives free text as the value of a setting and the audit names the setting without the text`() =
            suspendTest {
                val args =
                    buildJsonObject {
                        put("scope", "ORG")
                        put("key", Keys.INCIDENT_PREFIX)
                        put("value", "hunter2 is the password")
                    }

                assertEquals("invalid", tools.call(admin, "set_setting", args, internal = true).code)

                val r = recorded("set_setting")
                assertEquals(Keys.INCIDENT_PREFIX, r.details["arg.key"])
                assertFalse(r.details.values.any { "hunter2" in it }, "the audit stream holds the free text")
            }
    }
