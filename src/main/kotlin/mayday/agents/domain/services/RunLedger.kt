package mayday.agents.domain.services

import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.secondary.RunRepository
import mayday.alerting.domain.primary.Alerts
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.secondary.EventPublisher
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID

/** State changes of runs: each change is versioned, published, audited and noted on the subject. */
@Component
class RunLedger(
    private val runs: RunRepository,
    private val subjects: RunSubjects,
    private val alerts: Alerts,
    private val events: EventPublisher,
    private val clock: Clock,
    private val audit: AuditTrail,
) {
    /** Applies [f] with optimistic locking and retries a lost race. Null when [f] gives null: the run stays as it is. */
    suspend fun update(
        runId: UUID,
        f: (AgentRun) -> AgentRun?,
    ): AgentRun? {
        repeat(5) {
            val cur = runs.get(runId) ?: throw NotFound("Agent run")
            val next = f(cur)?.copy(version = cur.version + 1) ?: return null
            try {
                runs.save(next, cur.version)
                publish(next)
                return next
            } catch (_: Conflict) {
            }
        }
        throw Conflict("The run changed too often; try again")
    }

    /**
     * A successful run that requires approval waits in AWAITING_APPROVAL. A failed runbook run raises its alert to a person.
     * Null when the run already finished: nothing is changed, audited or noted.
     */
    suspend fun finish(
        runId: UUID,
        status: RunStatus,
        output: String,
        error: String,
        by: AuditActor? = null,
    ): AgentRun? {
        val done =
            update(runId) {
                val next = if (status == RunStatus.SUCCEEDED && it.requiresApproval) RunStatus.AWAITING_APPROVAL else status
                it.to(next)?.copy(
                    output = output.take(100_000),
                    error = error.take(4000),
                    finishedAt = if (next.terminal) clock.instant() else null,
                )
            } ?: return null
        audit.record(
            AuditCategory.AGENT,
            "run.${done.status.name.lowercase()}",
            by ?: done.agentActor(),
            done.target(),
            done.auditDetails(),
            outcome = if (status == RunStatus.FAILED) AuditOutcome.FAILURE else AuditOutcome.SUCCESS,
        )
        val agent = done.agent()
        if (done.runbookId != null && done.status in setOf(RunStatus.FAILED, RunStatus.CANCELLED)) {
            raiseToHuman(done.id, "The run ${done.status.name.lowercase()}: ${error.ifBlank { "no reason given" }.take(500)}")
        }
        when (done.status) {
            RunStatus.SUCCEEDED -> {
                if (output.isNotBlank()) subjects.note(done, output.take(20_000), agent)
            }

            RunStatus.AWAITING_APPROVAL -> {
                subjects.note(
                    done,
                    "${output.take(20_000)}\n\nThis patch waits for approval. A person must approve or reject it in Mayday.".trimStart(),
                    agent,
                )
            }

            RunStatus.FAILED -> {
                subjects.note(done, "${done.agentName} failed: ${error.take(500)}", agent)
            }

            else -> {
                Unit
            }
        }
        return done
    }

    /** Raises the alert of a runbook run to a person, once per run. */
    suspend fun raiseToHuman(
        runId: UUID,
        reason: String,
    ) {
        val run =
            update(runId) { cur -> cur.takeIf { it.raisedAt == null }?.copy(raisedAt = clock.instant()) } ?: return
        val actor = run.agent()
        audit.record(
            AuditCategory.AGENT,
            "run.raised_to_human",
            run.agentActor(),
            run.target(),
            run.auditDetails() + ("reason" to reason.take(500)),
        )
        run.alertId?.let { alerts.raiseToHuman(it, actor, reason) }
        if (run.subjectKind ==
            SubjectKind.INCIDENT
        ) {
            subjects.note(run, "${run.agentName} raised the alert to a person: ${reason.take(500)}", actor)
        }
    }

    suspend fun publish(run: AgentRun) =
        events.publish(
            DomainEvent(
                "agent_run.updated",
                run.id,
                clock.instant(),
                data =
                    mapOf(
                        "subjectId" to run.subjectId.toString(),
                        "status" to run.status.name,
                    ),
            ),
        )

    private fun AgentRun.agent() = Actor.Agent(agentId, agentName, onBehalfOf)
}
