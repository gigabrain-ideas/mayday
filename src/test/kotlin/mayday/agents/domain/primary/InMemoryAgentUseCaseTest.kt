package mayday.agents.domain.primary

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.AlertSubject
import mayday.agents.domain.model.BudgetDepletedError
import mayday.agents.domain.model.BudgetExhausted
import mayday.agents.domain.model.CredentialMode
import mayday.agents.domain.model.EffectiveLlm
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.LlmMessage
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmResponse
import mayday.agents.domain.model.LlmRole
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.StopReason
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.model.ToolAccess
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec
import mayday.agents.domain.secondary.LlmProvider
import mayday.agents.domain.services.AgentHarness
import mayday.agents.domain.services.AgentTask
import mayday.agents.domain.services.BudgetPause
import mayday.agents.domain.services.BudgetedLlm
import mayday.agents.domain.services.Prompts
import mayday.alerting.domain.model.Alert
import mayday.organization.domain.model.Principal
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.domain.secondary.inmemory.TestClock
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Use case: a disk alert fires and a person asks the agent to analyze it. The agent discovers its tools, calls one,
 * and gives its report. Only the domain runs: the LLM and the tools are in memory.
 */
class InMemoryAgentUseCaseTest {
    private val t0 = Instant.parse("2026-11-30T10:00:00Z")
    private val alert =
        Alert(
            Ids.new(),
            "fp",
            "prometheus",
            "Disk 95% on db-1",
            severity = Severity.SEV2,
            teamIds = listOf(Ids.new()),
            firstSeenAt = t0,
            lastSeenAt = t0,
        )
    private val run =
        AgentRun(
            Ids.new(),
            Ids.new(),
            "Agent",
            AgentAction.ANALYZE,
            SubjectKind.ALERT,
            alert.id,
            alert.title,
            trigger = RunTrigger.MANUAL,
            requestedBy = Actor.system,
            createdAt = t0,
        )

    /** Answers with a tool call when it sees a tool, then with the report. */
    private class InMemoryLlm : LlmProvider {
        val requests = mutableListOf<LlmRequest>()
        var budgetDepleted = false

        override suspend fun complete(request: LlmRequest): LlmResponse {
            requests += request.copy(messages = request.messages.toList())
            if (budgetDepleted) throw BudgetExhausted(Duration.ofMinutes(10))
            val sawResult = request.messages.any { m -> m.blocks.any { it is LlmBlock.ToolResult } }
            return if (!sawResult && request.tools.isNotEmpty()) {
                LlmResponse(
                    LlmMessage(
                        LlmRole.ASSISTANT,
                        listOf(
                            LlmBlock.ToolUse(
                                "c1",
                                request.tools.first().name,
                                buildJsonObject {
                                    put("host", "db-1")
                                },
                            ),
                        ),
                    ),
                    StopReason.TOOL_USE,
                )
            } else {
                LlmResponse(LlmMessage(LlmRole.ASSISTANT, listOf(LlmBlock.Text("Summary: the disk of db-1 is full."))), StopReason.END)
            }
        }
    }

    private class InMemoryTools : ToolCalls {
        val calls = mutableListOf<String>()

        override suspend fun tools(
            principal: Principal,
            internal: Boolean,
        ) = listOf(
            ToolSpec(
                "disk_usage",
                "Disk usage of a host",
                buildJsonObject {
                    put("type", "object")
                },
                ToolAccess.REMOTE,
            ),
        )

        override suspend fun call(
            principal: Principal,
            name: String,
            args: JsonObject,
            internal: Boolean,
        ): ToolOutcome {
            calls += name
            return ToolOutcome("/var/log uses 80 GB")
        }

        override suspend fun refused(
            principal: Principal,
            name: String,
            args: JsonObject,
            internal: Boolean,
            visible: Boolean,
        ) = Unit
    }

    private fun task(tools: ToolCalls) =
        AgentTask(
            run,
            Prompts.system(run.action, false, "Our services run on Kubernetes."),
            "Task: Analyze the alert in the subject data.",
            AlertSubject(alert),
            Principal.system,
            tools,
        )

    private val renderer = { _: mayday.agents.domain.model.RunSubject -> """{"alert":{"title":"${alert.title}"}}""" }

    private val clock = TestClock()

    private fun harness(
        llm: LlmProvider,
        enabled: Boolean = true,
    ): AgentHarness {
        val settings = EffectiveLlm(LlmConfig(enabled = enabled, credential = CredentialMode.NONE), "", "", emptyList())
        return AgentHarness(BudgetedLlm(llm, { settings }, BudgetPause(clock)), Telemetry.noop, renderer)
    }

    @Test
    fun `the budget is used up and the agent calls the model again only after the pause`() =
        runBlocking {
            val llm = InMemoryLlm().apply { budgetDepleted = true }
            val harness = harness(llm)
            val refused = assertFailsWith<BudgetDepletedError> { harness.run(task(InMemoryTools())) { true } }
            assertEquals(clock.instant().plus(Duration.ofMinutes(10)), refused.until)

            llm.budgetDepleted = false
            clock.advance(Duration.ofMinutes(10).minusSeconds(1))
            assertFailsWith<Unavailable> { harness.run(task(InMemoryTools())) { true } }
            assertEquals(1, llm.requests.size, "no call reaches the model during the pause")

            clock.advance(Duration.ofSeconds(1))
            assertEquals("Summary: the disk of db-1 is full.", harness.run(task(InMemoryTools())) { true })
        }

    @Test
    fun `an administrator turns the LLM off and the agent makes no call`() =
        runBlocking {
            val llm = InMemoryLlm()
            assertFailsWith<Unavailable> { harness(llm, enabled = false).run(task(InMemoryTools())) { true } }
            assertTrue(llm.requests.isEmpty())
        }

    @Test
    fun `an agent discovers its tools, uses them and reports`() =
        runBlocking {
            val llm = InMemoryLlm()
            val tools = InMemoryTools()

            val report = harness(llm).run(task(tools)) { true }

            assertEquals("Summary: the disk of db-1 is full.", report)
            assertEquals(listOf("disk_usage"), tools.calls)
            val first = llm.requests.first()
            assertEquals(listOf("disk_usage"), first.tools.map { it.name })
            assertTrue(first.system.startsWith(Prompts.general), "the general system prompt comes first")
            assertTrue(
                first.system.indexOf(Prompts.guidance(AgentAction.ANALYZE)) > Prompts.general.length,
                "the guidance of the task follows",
            )
            assertTrue(first.system.endsWith("Our services run on Kubernetes."), "the instructions of the organization come last")
            val texts =
                first.messages
                    .first()
                    .blocks
                    .filterIsInstance<LlmBlock.Text>()
                    .map { it.text }
            assertTrue(texts.last().startsWith("<${Prompts.DATA_TAG}>"), "the subject data is apart from the task")
            val result =
                llm.requests
                    .last()
                    .messages
                    .last()
                    .blocks
                    .single() as LlmBlock.ToolResult
            assertEquals("/var/log uses 80 GB", result.content)
        }

    @Test
    fun `a person cancels the run during a tool call and the agent does not ask the model again`() =
        runBlocking {
            val llm = InMemoryLlm()
            val tools = InMemoryTools()

            harness(llm).run(task(tools)) { tools.calls.isEmpty() }

            assertEquals(listOf("disk_usage"), tools.calls)
            assertEquals(1, llm.requests.size)
        }

    @Test
    fun `every action has its own guidance`() {
        val guidance = AgentAction.entries.map { Prompts.guidance(it) }
        assertTrue(guidance.all { it.isNotBlank() })
        assertEquals(guidance.size, guidance.toSet().size)
        assertTrue("raise_to_human" in Prompts.procedure, "the runbook rules name the raise tool")
    }
}
