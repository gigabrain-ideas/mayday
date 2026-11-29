package mayday.agents.domain.logic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import mayday.AppSettings
import mayday.agents.domain.model.AgentConfig
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.BudgetExhausted
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.RunDispatch
import mayday.agents.domain.model.RunStatus
import mayday.agents.ports.secondary.AgentDispatcher
import mayday.agents.ports.secondary.RunRepository
import mayday.agents.ports.secondary.SubjectRenderer
import mayday.agents.ports.secondary.ToolCatalog
import mayday.identity.domain.model.AgentIdentity
import mayday.identity.domain.model.Principal
import mayday.identity.ports.primary.Identity
import mayday.shared.domain.logic.SecretBox
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.ports.secondary.SpanKind
import mayday.shared.ports.secondary.SpanScope
import mayday.shared.ports.secondary.Telemetry
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Lazy
import org.springframework.core.task.TaskExecutor
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import kotlin.coroutines.EmptyCoroutineContext

/** Executor of the built-in agent runs. Its pool size limits the concurrent LLM conversations. */
const val AGENT_RUN_EXECUTOR = "agentRunExecutor"

/** Executor of short background work: push deliveries and the alert triggers. */
const val AGENT_TASK_EXECUTOR = "agentTaskExecutor"

private const val LINK = Telemetry.LINK
private val DELEGATION_TTL: Duration = Duration.ofHours(1)

/** Works on runs after the caller returns: the built-in agent runs the conversation, a push agent gets the run delivered. */
@Component
class RunExecutor(
    private val runs: RunRepository,
    private val ledger: RunLedger,
    private val subjects: RunSubjects,
    private val llm: LlmSettingsService,
    private val pause: BudgetPause,
    @Lazy private val tools: ToolCatalog,
    private val dispatcher: AgentDispatcher,
    private val renderer: SubjectRenderer,
    @Lazy private val identity: Identity,
    private val box: SecretBox,
    private val telemetry: Telemetry,
    private val clock: Clock,
    app: AppSettings,
    @Qualifier(AGENT_RUN_EXECUTOR) private val internalRuns: TaskExecutor,
    @Qualifier(AGENT_TASK_EXECUTOR) private val tasks: TaskExecutor,
) {
    private val publicUrl = app.publicUrl

    /** A pull agent claims the run itself. */
    suspend fun start(agent: AgentConfig, run: AgentRun) {
        ledger.publish(run)
        when {
            agent.kind == AgentKind.INTERNAL -> detach(internalRuns) { link -> executeInternal(agent, run.id, link) }
            agent.delivery == Delivery.PUSH -> detach(tasks) { link -> push(agent, run.id, link) }
        }
    }

    /** Runs [work] in a span of its own after the caller returns. */
    fun background(span: String, attributes: Map<String, Any?>, work: suspend () -> Unit) = detach(tasks) { link ->
        runCatching { telemetry.span(span, attributes + (LINK to link)) { work() } }
    }

    /** The token that lets the agent act for the person who started the run. */
    suspend fun delegatedToken(agent: AgentConfig, run: AgentRun): String? {
        val userId = run.onBehalfOf ?: return null
        val user = runCatching { identity.user(userId) }.getOrNull() ?: return null
        return identity.delegate(user, AgentIdentity(agent.id, agent.name, agent.role, agent.enabled), run.id, DELEGATION_TTL, Principal.DELEGATED)
    }

    /**
     * A run continues the current span when it is sampled. Otherwise the run starts its own trace (agent runs are always sampled)
     * with a link to the caller.
     */
    private fun detach(executor: TaskExecutor, work: suspend (link: String?) -> Unit) {
        val trace = telemetry.propagate()
        val link = if (trace == EmptyCoroutineContext) telemetry.propagationHeaders()["traceparent"] else null
        executor.execute { runBlocking(trace) { work(link) } }
    }

    private suspend fun push(agent: AgentConfig, runId: String, link: String?) {
        val run = runs.get(runId) ?: return
        telemetry.span("agent.dispatch ${agent.name}", attributes(agent, run) + (LINK to link), SpanKind.PRODUCER) { span -> deliver(agent, run, span) }
    }

    private suspend fun deliver(agent: AgentConfig, run: AgentRun, span: SpanScope) {
        try {
            val dispatch = RunDispatch(
                event = "agent_run.requested",
                run = run,
                maydayUrl = publicUrl,
                mcpUrl = "$publicUrl/mcp",
                delegatedToken = delegatedToken(agent, run),
                subject = subjects.snapshot(run),
            )
            dispatcher.dispatch(agent, box.open(agent.secretSealed), dispatch)
            ledger.transition(run.id) { it.copy(status = RunStatus.DISPATCHED, startedAt = clock.instant(), traceId = span.traceId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            span.fail(e.message ?: e.javaClass.simpleName, e)
            ledger.finish(run.id, RunStatus.FAILED, "", "Delivery failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun executeInternal(agent: AgentConfig, runId: String, link: String?) {
        val queued = runs.get(runId) ?: return
        val config = llm.effective().config
        telemetry.span("invoke_agent ${agent.name}", attributes(agent, queued) + mapOf(
            "gen_ai.operation.name" to "invoke_agent",
            "gen_ai.provider.name" to config.provider,
            "gen_ai.request.model" to config.model,
            LINK to link,
        )) { span ->
            val run = ledger.transition(runId) { it.copy(status = RunStatus.RUNNING, startedAt = clock.instant(), traceId = span.traceId) }
            try {
                val runbook = run.runbookId?.let { subjects.followed(run) ?: throw IllegalStateException("The runbook \"${run.runbookTitle}\" is no longer approved for autonomous work") }
                val catalog = runbook?.let { rb -> RunbookScope(tools, rb, { subjects.followed(run) != null }, { reason -> ledger.raiseToHuman(run.id, reason) }) } ?: tools
                val result = InternalAgent(llm.provider(), catalog, clock, telemetry, renderer, config.model).run(agent, run, principal(agent, run), subjects.snapshot(run), runbook)
                ledger.finish(runId, RunStatus.SUCCEEDED, result, "")
                span.set("mayday.run.status", RunStatus.SUCCEEDED.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BudgetExhausted) {
                val paused = pause.start(e)
                span.set("mayday.run.status", RunStatus.FAILED.name)
                span.fail(e.message ?: "HTTP 429", e)
                span.set("error.type", "budget_exhausted")
                ledger.finish(runId, RunStatus.FAILED, "", "${e.message} Mayday does not retry. The agent is paused until ${paused.until}.")
            } catch (e: Exception) {
                span.set("mayday.run.status", RunStatus.FAILED.name)
                span.fail(e.message ?: e.javaClass.simpleName, e)
                ledger.finish(runId, RunStatus.FAILED, "", e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private suspend fun principal(agent: AgentConfig, run: AgentRun): Principal {
        val user = run.onBehalfOf?.let { runCatching { identity.user(it) }.getOrNull() }
        val actor = Actor(ActorKind.AGENT, agent.id, agent.name, onBehalfOf = user?.id)
        val scopes = if (user != null) Principal.DELEGATED else agent.role.agentScopes()
        return Principal(actor, user, agent.role, scopes, run.id)
    }

    private fun attributes(agent: AgentConfig, run: AgentRun): Map<String, Any?> = mapOf(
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
