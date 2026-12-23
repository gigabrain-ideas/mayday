package mayday.agents.domain.primary

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmInput
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.model.ToolAccess
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.primary.LlmSettings
import mayday.agents.domain.secondary.ToolCatalog
import mayday.agents.infrastructure.llm.BudgetExhausted
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.primary.Alerts
import mayday.eventually
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.Principal
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ComponentTest
class BudgetExhaustedTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val agentRuns: AgentRuns,
        private val invocation: AgentInvocation,
        private val llmSettings: LlmSettings,
        private val alerts: Alerts,
        private val incidents: Incidents,
    ) {
        private suspend fun incident() =
            asCaller(f.member) {
                incidents.declare(NewIncident("Checkout down", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
            }

        @Test
        fun `HTTP 429 fails the run once, without retry, and pauses the agent`() =
            suspendTest {
                f.enableLlm()
                val i = incident()
                f.llm.fail(BudgetExhausted(Duration.ofMinutes(10)))
                val run =
                    f.awaitRun(
                        asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, null, "") }.id,
                    )
                assertEquals(RunStatus.FAILED, run.status)
                assertTrue(run.error.contains("HTTP 429"), run.error)
                assertTrue(run.error.contains("does not retry"), run.error)
                assertEquals(1, f.llm.requests.size, "exactly one call reaches the gateway")

                val view = asCaller(f.viewer) { llmSettings.llm() }
                val until = assertNotNull(view.pausedUntil)
                assertTrue(
                    until.isAfter(Instant.now().plus(Duration.ofMinutes(9))) && until.isBefore(Instant.now().plus(Duration.ofMinutes(11))),
                )
                assertTrue(view.pauseReason.contains("429"))

                val e =
                    assertFailsWith<Unavailable> {
                        asCaller(
                            f.member,
                        ) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, null, "") }
                    }
                assertTrue(e.message!!.contains("budget"))
                assertEquals(1, f.llm.requests.size, "a paused agent makes no call")
            }

        @Test
        fun `a paused agent skips automatic triggers and alerting goes on`() =
            suspendTest {
                f.enableLlm()
                f.llm.fail(BudgetExhausted(null))
                val first = asCaller(f.member) { alerts.ingest(AlertSignal("Errors", Severity.SEV2, listOf("checkout"))) }
                assertNotNull(first.incidentKey)
                eventually {
                    f.store.runs
                        .recent(10)
                        .any { it.status == RunStatus.FAILED }
                }
                val pausedUntil = assertNotNull(asCaller(f.viewer) { llmSettings.llm() }.pausedUntil)
                assertTrue(
                    pausedUntil.isAfter(Instant.now().plus(Duration.ofMinutes(14))),
                    "default pause without Retry-After is 15 minutes",
                )

                val storm =
                    (1..20).map {
                        asCaller(
                            f.member,
                        ) { alerts.ingest(AlertSignal("Storm $it", Severity.SEV2, listOf("checkout"))) }
                    }
                assertTrue(storm.all { it.incidentKey != null }, "every alert still opens its incident")
                f.awaitBackground()
                assertEquals(
                    1,
                    f.store.runs
                        .recent(50)
                        .size,
                    "no new runs while paused",
                )
                assertEquals(1, f.llm.requests.size)
            }

        @Test
        fun `changing the LLM settings resumes a paused agent`() =
            suspendTest {
                f.enableLlm()
                val i = incident()
                f.llm.fail(BudgetExhausted(Duration.ofHours(1)))
                f.awaitRun(asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, null, "") }.id)
                assertNotNull(asCaller(f.viewer) { llmSettings.llm() }.pausedUntil)
                asCaller(f.admin) { llmSettings.updateLlm(LlmInput(enabled = true)) }
                assertNull(asCaller(f.viewer) { llmSettings.llm() }.pausedUntil)
                f.llm.answer("Analysis done")
                assertEquals(
                    RunStatus.SUCCEEDED,
                    f
                        .awaitRun(
                            asCaller(f.member) {
                                invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, null, "")
                            }.id,
                        ).status,
                )
            }

        @Test
        fun `a 429 from a tool goes back to the model as a tool error`() =
            suspendTest {
                val tool =
                    object : ToolCatalog {
                        override suspend fun tools(
                            principal: Principal,
                            internal: Boolean,
                        ) = listOf(ToolSpec("gw__query", "Query metrics", buildJsonObject { put("type", "object") }, ToolAccess.REMOTE))

                        override suspend fun call(
                            principal: Principal,
                            name: String,
                            args: JsonObject,
                            internal: Boolean,
                        ): ToolOutcome =
                            if (name ==
                                "gw__query"
                            ) {
                                throw BudgetExhausted(Duration.ofSeconds(30))
                            } else {
                                ToolOutcome("Unknown tool '$name'", true)
                            }
                    }
                f.extraTools.add(tool)
                f.enableLlm()
                val i =
                    asCaller(f.member) { incidents.declare(NewIncident("Latency", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
                f.llm.toolCall("gw__query", buildJsonObject { })
                f.llm.answer("The metrics tool is out of budget.")
                val run =
                    f.awaitRun(
                        asCaller(f.member) { invocation.invoke(AgentAction.ANALYZE, SubjectKind.INCIDENT, i.id, null, "") }.id,
                    )
                assertEquals(RunStatus.SUCCEEDED, run.status)
                val result =
                    f.llm.requests
                        .last()
                        .messages
                        .flatMap { it.blocks }
                        .filterIsInstance<LlmBlock.ToolResult>()
                        .single()
                assertTrue(result.isError && result.content.contains("429"))
                assertNull(asCaller(f.viewer) { llmSettings.llm() }.pausedUntil, "a tools gateway refusal does not pause the LLM")
            }
    }
