package mayday.agents.domain.services

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentLinks
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.BudgetDepletedError
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.RunDispatch
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.secondary.AgentDispatcher
import mayday.agents.domain.secondary.AgentRepository
import mayday.agents.domain.secondary.RunRepository
import mayday.shared.domain.secondary.SpanKind
import mayday.shared.domain.secondary.SpanScope
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.domain.services.SecretBox
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.TaskExecutor
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext

/** Executor of the built-in agent runs. Its pool size limits the concurrent LLM conversations. */
const val AGENT_RUN_EXECUTOR = "agentRunExecutor"

/** Executor of short background work: push deliveries and the alert triggers. */
const val AGENT_TASK_EXECUTOR = "agentTaskExecutor"

private const val LINK = Telemetry.LINK

/** Works on runs after the caller returns: the built-in agent runs its task, a push agent gets its task delivered. */
@Component
class RunExecutor(
    private val agents: AgentRepository,
    private val runs: RunRepository,
    private val ledger: RunLedger,
    private val builder: AgentBuilder,
    private val harness: AgentHarness,
    private val dispatcher: AgentDispatcher,
    private val box: SecretBox,
    private val telemetry: Telemetry,
    private val clock: Clock,
    private val links: AgentLinks,
    @Qualifier(AGENT_RUN_EXECUTOR) private val internalRuns: TaskExecutor,
    @Qualifier(AGENT_TASK_EXECUTOR) private val tasks: TaskExecutor,
) {
    /** A pull agent claims the run itself. */
    suspend fun start(run: AgentRun) {
        ledger.publish(run)
        val agent = agentFor(run) ?: return
        when {
            agent.kind == AgentKind.INTERNAL -> detach(internalRuns) { link -> executeInternal(run.id, link) }
            agent.delivery == Delivery.PUSH -> detach(tasks) { link -> push(run.id, link) }
        }
    }

    /** Delivers the runs that wait for a claim of [agentId], after the agent changed from pull to push. */
    suspend fun deliverQueued(agentId: UUID) =
        runs
            .active()
            .filter { it.agentId == agentId && it.status == RunStatus.QUEUED }
            .sortedBy { it.createdAt }
            .forEach { start(it) }

    /** The agent as it is now, because a run can wait. Null when the agent is disabled: the run then fails. */
    private suspend fun agentFor(run: AgentRun): Agent? {
        agents.get(run.agentId)?.takeIf { it.enabled }?.let { return it }
        ledger.finish(run.id, RunStatus.FAILED, "", "${run.agentName} is disabled")
        return null
    }

    /** Runs [work] in a span of its own after the caller returns. */
    fun background(
        span: String,
        attributes: Map<String, Any?>,
        work: suspend () -> Unit,
    ) = detach(tasks) { link ->
        runCatching { telemetry.span(span, attributes + (LINK to link)) { work() } }
    }

    /** The token that lets the agent act for the person who started the run. */
    fun delegatedToken(run: AgentRun): String? = run.delegatedTokenSealed.ifEmpty { null }?.let(box::open)

    /**
     * A run continues the current span when it is sampled. Otherwise the run starts its own trace (agent runs are always sampled)
     * with a link to the caller.
     */
    private fun detach(
        executor: TaskExecutor,
        work: suspend (link: String?) -> Unit,
    ) {
        val trace = telemetry.propagate()
        val link = if (trace == EmptyCoroutineContext) telemetry.propagationHeaders()["traceparent"] else null
        executor.execute { runBlocking(trace) { work(link) } }
    }

    private suspend fun push(
        runId: UUID,
        link: String?,
    ) {
        val run = runs.get(runId)?.takeIf { it.status == RunStatus.QUEUED } ?: return
        val agent = agentFor(run)?.takeIf { it.delivery == Delivery.PUSH } ?: return
        telemetry.span(
            "agent.dispatch ${agent.name}",
            attributes(agent, run) + (LINK to link),
            SpanKind.PRODUCER,
        ) { span -> deliver(agent, run, span) }
    }

    private suspend fun deliver(
        agent: Agent,
        run: AgentRun,
        span: SpanScope,
    ) {
        // The status changes before the webhook goes out, so that a run is delivered once.
        ledger.update(run.id) { it.to(RunStatus.DISPATCHED)?.copy(startedAt = clock.instant(), traceId = span.traceId) } ?: return
        try {
            val task = builder.build(agent, run)
            val dispatch =
                RunDispatch(
                    event = "agent_run.requested",
                    run = run,
                    maydayUrl = links.mayday,
                    mcpUrl = links.mcp,
                    delegatedToken = delegatedToken(run),
                    subject = task.subject,
                    instructions = task.instructions,
                    task = task.task,
                )
            dispatcher.dispatch(agent, box.open(agent.secretSealed), dispatch)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            span.fail(e.message ?: e.javaClass.simpleName, e)
            ledger.finish(run.id, RunStatus.FAILED, "", "Delivery failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun executeInternal(
        runId: UUID,
        link: String?,
    ) {
        val queued = runs.get(runId) ?: return
        val agent = agentFor(queued) ?: return
        telemetry.span(
            "invoke_agent ${agent.name}",
            attributes(agent, queued) + mapOf("gen_ai.operation.name" to "invoke_agent", LINK to link),
        ) { span ->
            val run =
                ledger.update(runId) { it.to(RunStatus.RUNNING)?.copy(startedAt = clock.instant(), traceId = span.traceId) }
                    ?: return@span
            try {
                val task = builder.build(agent, run)
                if (run.runbookId != null &&
                    task.runbook == null
                ) {
                    throw IllegalStateException("The runbook \"${run.runbookTitle}\" is no longer approved for autonomous work")
                }
                val result = harness.run(task) { runs.get(runId)?.status?.active == true }
                val done = ledger.finish(runId, RunStatus.SUCCEEDED, result, "")
                span.set("mayday.run.status", if (done == null) runs.get(runId)?.status?.name else RunStatus.SUCCEEDED.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BudgetDepletedError) {
                span.set("mayday.run.status", RunStatus.FAILED.name)
                span.fail(e.message ?: "budget depleted", e)
                span.set("error.type", "budget_exhausted")
                ledger.finish(runId, RunStatus.FAILED, "", "${e.message} Mayday does not retry. The agent is paused.")
            } catch (e: Exception) {
                span.set("mayday.run.status", RunStatus.FAILED.name)
                span.fail(e.message ?: e.javaClass.simpleName, e)
                ledger.finish(runId, RunStatus.FAILED, "", e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun attributes(
        agent: Agent,
        run: AgentRun,
    ): Map<String, Any?> =
        mapOf(
            "gen_ai.agent.id" to agent.id,
            "gen_ai.agent.name" to agent.name,
            "gen_ai.conversation.id" to run.id,
            "mayday.run.id" to run.id,
            "mayday.run.action" to run.action.name,
            "mayday.run.trigger" to run.trigger.name,
            "mayday.run.subject_kind" to run.subjectKind.name,
            "mayday.run.subject_id" to run.subjectId,
            "mayday.run.subject" to run.subjectLabel,
            "mayday.run.on_behalf_of" to run.onBehalfOf,
        )
}
