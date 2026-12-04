package mayday.agents.domain.services

import mayday.AppSettings
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.RunSubject
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.secondary.ToolCatalog
import mayday.organization.domain.model.Principal
import mayday.organization.domain.primary.Identity
import mayday.runbooks.domain.model.Runbook
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Component
import java.time.Clock

/** An agent set up for one run: its instructions, the facts of its task, the subject data, its identity and its tools. */
class AgentTask(
    val run: AgentRun,
    val instructions: String,
    val task: String,
    val subject: RunSubject,
    val principal: Principal,
    val tools: ToolCatalog,
) {
    val runbook: Runbook? get() = subject.runbook
}

/** Sets up an agent for the task of a run, from the stored agent, the run and its subject. */
@Component
class AgentBuilder(
    private val subjects: RunSubjects,
    private val ledger: RunLedger,
    @Lazy private val tools: ToolCatalog,
    @Lazy private val identity: Identity,
    private val clock: Clock,
    app: AppSettings,
) {
    private val runbookLinks = "${app.publicUrl.trimEnd('/')}/runbooks/"

    suspend fun build(
        agent: Agent,
        run: AgentRun,
    ): AgentTask {
        val subject = subjects.snapshot(run)
        val runbook = subject.runbook
        val catalog =
            runbook?.let { rb ->
                RunbookScope(tools, rb, { subjects.followed(run) != null }, { reason -> ledger.raiseToHuman(run.id, reason) })
            }
                ?: tools
        return AgentTask(
            run,
            Prompts.system(run.action, runbook != null, agent.instructions),
            task(run, runbook),
            subject,
            principal(agent, run),
            catalog,
        )
    }

    /** The facts of the run. The guidance of the task is in the instructions. */
    private fun task(
        run: AgentRun,
        runbook: Runbook?,
    ): String =
        buildString {
            append("Current time: ${clock.instant()}\n")
            append("Task: ${run.action.label} ")
            append(if (run.subjectKind == SubjectKind.INCIDENT) run.subjectLabel else "the alert in the subject data")
            append('.')
            if (run.action == AgentAction.PATCH &&
                run.requiresApproval
            ) {
                append("\nA person must approve the patch in Mayday before anyone applies it.")
            }
            if (run.action == AgentAction.ALERT_RULE) append("\nRunbook link: $runbookLinks<runbook id>")
            if (run.prompt.isNotBlank()) append("\n\nInstructions from the person who started this run:\n${run.prompt}")
            if (runbook !=
                null
            ) {
                append("\n\nApproved runbook \"${runbook.title}\" for the alert with id ${run.alertId.orEmpty()}:\n${runbook.body}")
            }
        }

    private suspend fun principal(
        agent: Agent,
        run: AgentRun,
    ): Principal {
        val user = run.onBehalfOf?.let { runCatching { identity.user(it) }.getOrNull() }
        val actor = Actor(ActorKind.AGENT, agent.id, agent.name, onBehalfOf = user?.id)
        val scopes = if (user != null) Principal.DELEGATED else agent.role.agentScopes()
        return Principal(actor, user, agent.role, scopes, run.id)
    }
}
