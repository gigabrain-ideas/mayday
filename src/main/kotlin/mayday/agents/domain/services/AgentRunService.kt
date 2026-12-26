package mayday.agents.domain.services

import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.ClaimedRun
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.model.TriggerEvent
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.primary.Agents
import mayday.agents.domain.secondary.AgentRepository
import mayday.agents.domain.secondary.RunRepository
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.secondary.AlertAutomation
import mayday.alerting.domain.secondary.RunbookCoverage
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.organization.domain.model.AgentIdentity
import mayday.organization.domain.model.DelegatedRun
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.secondary.AgentIdentityLookup
import mayday.organization.domain.services.Access
import mayday.organization.domain.services.CanRead
import mayday.organization.domain.services.CanWrite
import mayday.organization.domain.services.audit
import mayday.organization.domain.services.caller
import mayday.policy.domain.model.Keys
import mayday.policy.domain.primary.PolicyReader
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.primary.Runbooks
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Unavailable
import mayday.shared.domain.services.SecretBox
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.util.UUID

private const val DEFAULT_CLAIM = 5
private const val MAX_CLAIM = 50

@Service
class AgentRunService(
    private val agents: AgentRepository,
    private val runs: RunRepository,
    private val ledger: RunLedger,
    private val subjects: RunSubjects,
    private val executor: RunExecutor,
    private val builder: AgentBuilder,
    private val clock: Clock,
    private val audit: AuditTrail,
) : AgentRuns,
    AgentIdentityLookup,
    RunbookCoverage {
    override suspend fun find(agentId: UUID): AgentIdentity? = agents.get(agentId)?.identity()

    override suspend fun byClientId(clientId: String): AgentIdentity? = agents.byClientId(clientId)?.identity()

    override suspend fun byTeam(teamId: UUID): List<AgentIdentity> = agents.list().filter { teamId in it.teams }.map { it.identity() }

    override suspend fun setTeam(
        agentId: UUID,
        teamId: UUID,
        role: TeamRole?,
    ): AgentIdentity {
        val a = agents.get(agentId) ?: throw NotFound("Agent")
        val next = a.copy(teams = if (role == null) a.teams - teamId else a.teams + (teamId to role), updatedAt = clock.instant())
        if (next.teams != a.teams) agents.save(next)
        return next.identity()
    }

    override suspend fun delegatedRun(delegationId: String): DelegatedRun? {
        val run = runs.byDelegation(delegationId)?.takeIf { it.status.active } ?: return null
        return DelegatedRun(run.id, find(run.agentId) ?: return null, run.onBehalfOf ?: return null)
    }

    override suspend fun runActive(runId: UUID): Boolean = runs.get(runId)?.status?.active == true

    override suspend fun claim(limit: Int?): List<ClaimedRun> {
        val by = caller()
        if (!by.isAgent || by.isDelegated) throw Forbidden("Only an agent identity can claim runs")
        val agent = by.actor.id?.let { agents.get(it) } ?: throw NotFound("Agent")
        if (agent.delivery != Delivery.PULL) throw Forbidden("Only a pull agent claims runs. Mayday delivers the runs of ${agent.name}.")
        return runs.claim(agent.id, (limit ?: DEFAULT_CLAIM).coerceIn(1, MAX_CLAIM), clock.instant()).mapNotNull {
            ledger.publish(it)
            audit.record(AuditCategory.AGENT, "run.claimed", by.audit(), it.target(), it.auditDetails())
            claimed(agent, it)
        }
    }

    /** Null when the run cannot be set up, for example because its person is disabled: that run fails and the other claimed runs go on. */
    private suspend fun claimed(
        agent: Agent,
        run: AgentRun,
    ): ClaimedRun? =
        try {
            val task = builder.build(agent, run)
            ClaimedRun(run, executor.delegatedToken(run), task.subject, task.instructions, task.task)
        } catch (e: DomainException) {
            ledger.finish(run.id, RunStatus.FAILED, "", e.message.orEmpty())
            null
        }

    override suspend fun complete(
        runId: UUID,
        success: Boolean,
        output: String,
        error: String,
    ): AgentRun {
        val by = caller()
        if (!by.isAgent) throw Forbidden("Only the agent that owns the run can complete it")
        ownActiveRun(by, runId)
        return ledger.finish(runId, if (success) RunStatus.SUCCEEDED else RunStatus.FAILED, output, error, by.audit()) ?: throw finished()
    }

    override suspend fun progress(
        runId: UUID,
        text: String,
    ): AgentRun {
        val by = caller()
        val run = ownActiveRun(by, runId)
        val next =
            ledger.update(runId) {
                val now = clock.instant()
                it.to(RunStatus.RUNNING)?.copy(startedAt = it.startedAt ?: now, lastReportAt = now)
            } ?: throw finished()
        if (text.isNotBlank()) subjects.note(run, text.trim(), Actor.Agent(run.agentId, run.agentName, run.onBehalfOf))
        return next
    }

    @CanWrite
    override suspend fun cancel(runId: UUID): AgentRun {
        val by = caller()
        val run = runs.get(runId) ?: throw NotFound("Agent run")
        if (run.status.terminal) return run
        return ledger.finish(runId, RunStatus.CANCELLED, run.output, "Cancelled by ${by.actor.name}", by.audit())
            ?: runs.get(runId)
            ?: throw NotFound("Agent run")
    }

    override suspend fun approve(runId: UUID): AgentRun {
        val by = caller()
        val run = awaitingDecision(by, runId)
        val done =
            ledger.update(runId) {
                decided(it)
                    .to(RunStatus.SUCCEEDED)
                    ?.copy(approvedBy = by.actor, approvedAt = clock.instant(), finishedAt = clock.instant())
            } ?: throw finished()
        audit.record(AuditCategory.AGENT, "run.approved", by.audit(), done.target(), done.auditDetails())
        subjects.note(done, "${by.actor.name} approved the patch of ${run.agentName}.", by.actor)
        return done
    }

    override suspend fun reject(
        runId: UUID,
        reason: String,
    ): AgentRun {
        val by = caller()
        val run = awaitingDecision(by, runId)
        val why = reason.trim().take(2000)
        val done =
            ledger.update(runId) {
                decided(it)
                    .to(RunStatus.REJECTED)
                    ?.copy(error = "Rejected by ${by.actor.name}: $why".take(4000), finishedAt = clock.instant())
            } ?: throw finished()
        audit.record(AuditCategory.AGENT, "run.rejected", by.audit(), done.target(), done.auditDetails() + ("reason" to why))
        subjects.note(done, "${by.actor.name} rejected the patch of ${run.agentName}: $why", by.actor)
        return done
    }

    override suspend fun reapStale(maxAge: Duration) {
        val limit = clock.instant().minus(maxAge)
        runs.active().filter { (it.lastReportAt ?: it.startedAt ?: it.createdAt).isBefore(limit) }.forEach {
            ledger.finish(it.id, RunStatus.FAILED, it.output, "The agent did not report a result in time", AuditActor.system)
        }
    }

    /**
     * An automated agent resolves [alert] with no person: only an active run of that agent, started by this alert, whose runbook is still
     * approved, covers the alert and allows `resolve_alert`.
     */
    override suspend fun runbookFor(
        alert: Alert,
        agent: Actor,
    ): UUID? {
        if (!agent.automated) return null
        val candidates = runs.bySubject(alert.id) + (alert.incidentId?.let { runs.bySubject(it) } ?: emptyList())
        return candidates
            .asSequence()
            .filter { it.agentId == agent.id && it.alertId == alert.id && it.status.active && it.runbookId != null && it.raisedAt == null }
            .firstNotNullOfOrNull { run -> subjects.followed(run)?.takeIf { Runbook.RESOLVE in it.allowedTools }?.id }
    }

    private suspend fun ownActiveRun(
        by: Principal,
        runId: UUID,
    ): AgentRun {
        val run = runs.get(runId) ?: throw NotFound("Agent run")
        if (run.agentId != by.actor.id) throw Forbidden("This run belongs to another agent")
        if (!run.status.active) throw finished()
        return run
    }

    private fun finished() = Conflict("The run is already finished")

    private suspend fun awaitingDecision(
        by: Principal,
        runId: UUID,
    ): AgentRun {
        Access.requireWrite(by)
        if (by.user == null || by.isAgent || by.isDelegated) throw Forbidden("Only a person can approve or reject a patch")
        return decided(runs.get(runId) ?: throw NotFound("Agent run"))
    }

    private fun decided(run: AgentRun) =
        run.takeIf { it.status == RunStatus.AWAITING_APPROVAL } ?: throw Conflict("The run does not wait for approval")
}
