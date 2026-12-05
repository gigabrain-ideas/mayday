package mayday.agents.domain.primary

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec
import mayday.agents.domain.secondary.ToolCatalog
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.Principal
import mayday.organization.domain.services.asCaller
import mayday.runbooks.domain.model.AlertMatch
import mayday.runbooks.domain.model.RunbookInput
import mayday.runbooks.domain.primary.Runbooks
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@ComponentTest
class AlertRuleAgentTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val invocation: AgentInvocation,
        private val incidents: Incidents,
        private val runbooks: Runbooks,
    ) {
        /** The repository tools that the organization grants, as an MCP server with an allowlist would. */
        private val pullRequests = CopyOnWriteArrayList<JsonObject>()
        private val repository =
            object : ToolCatalog {
                private val schema = buildJsonObject { put("type", "object") }

                override suspend fun tools(
                    principal: Principal,
                    internal: Boolean,
                ) = listOf(
                    ToolSpec("repo__search_code", "Search code in the repositories", schema),
                    ToolSpec("repo__create_pull_request", "Open a pull request", schema, write = true),
                )

                override suspend fun call(
                    principal: Principal,
                    name: String,
                    args: JsonObject,
                    internal: Boolean,
                ) = when (name) {
                    "repo__search_code" -> ToolOutcome("acme/alerts: rules/checkout.yaml")
                    "repo__create_pull_request" -> ToolOutcome("https://git.example/acme/alerts/pull/7").also { pullRequests += args }
                    else -> ToolOutcome("Unknown tool '$name'", true, "not_found")
                }
            }

        @BeforeTest
        fun grant() {
            f.extraTools.add(repository)
        }

        private suspend fun resolvedIncident() =
            asCaller(f.member) {
                incidents.declare(NewIncident("Checkout pool exhausted", severity = Severity.SEV2, teamIds = listOf(f.team.id))).also {
                    incidents.saveResolution(it.id, "The connection pool of checkout-db was full. No alert fired.")
                }
            }

        @Test
        fun `the agent opens a pull request with the rule and the runbook link through the granted repository tools`() =
            suspendTest {
                f.enableLlm()
                val i = resolvedIncident()
                val runbook =
                    asCaller(f.lead) {
                        runbooks.create(
                            RunbookInput(
                                listOf(f.team.id),
                                "Restore the pool",
                                "1. Open the dashboard.",
                                AlertMatch(source = "prometheus"),
                            ),
                        )
                    }
                val link = "http://mayday.test/runbooks/${runbook.id}"
                f.llm.toolCall("repo__search_code", buildJsonObject { put("query", "groups: alert:") })
                f.llm.toolCall("list_runbooks", buildJsonObject { put("team", f.team.id.toString()) })
                f.llm.toolCall(
                    "repo__create_pull_request",
                    buildJsonObject {
                        put("repository", "acme/alerts")
                        put("path", "rules/checkout.yaml")
                        put("content", "- alert: CheckoutDbPoolFull\n  labels: {team: checkout}\n  annotations: {runbook_url: $link}")
                    },
                )
                f.llm.answer("https://git.example/acme/alerts/pull/7")

                val run = f.awaitRun(asCaller(f.member) { invocation.invoke(AgentAction.ALERT_RULE, SubjectKind.INCIDENT, i.id) }.id)

                assertEquals(RunStatus.SUCCEEDED, run.status)
                assertTrue(
                    pullRequests
                        .single()["content"]!!
                        .jsonPrimitive.content
                        .contains("runbook_url: $link"),
                )
                val first = f.llm.requests.first()
                assertTrue(first.system.contains("runbook_url"))
                assertTrue(
                    first.messages.first().blocks.filterIsInstance<LlmBlock.Text>().any {
                        it.text.contains("Runbook link: http://mayday.test/runbooks/<runbook id>")
                    },
                )
                assertTrue(first.tools.any { it.name == "repo__create_pull_request" })
            }

        @Test
        fun `the agent cannot use a repository tool that the organization did not grant`() =
            suspendTest {
                f.enableLlm()
                val i = resolvedIncident()
                f.llm.toolCall("repo__merge_pull_request", buildJsonObject { put("number", 7) })
                f.llm.answer("I cannot merge.")

                val run = f.awaitRun(asCaller(f.member) { invocation.invoke(AgentAction.ALERT_RULE, SubjectKind.INCIDENT, i.id) }.id)

                assertEquals(RunStatus.SUCCEEDED, run.status)
                val result =
                    f.llm.requests
                        .last()
                        .messages
                        .flatMap { it.blocks }
                        .filterIsInstance<LlmBlock.ToolResult>()
                        .single()
                assertTrue(result.isError)
                assertTrue(
                    f.llm.requests
                        .first()
                        .tools
                        .none { it.name == "repo__merge_pull_request" },
                )
                assertTrue(pullRequests.isEmpty())
            }

        @Test
        fun `a viewer cannot start the alert rule agent`() =
            suspendTest {
                val i = resolvedIncident()
                assertFailsWith<Forbidden> { asCaller(f.viewer) { invocation.invoke(AgentAction.ALERT_RULE, SubjectKind.INCIDENT, i.id) } }
            }
    }
