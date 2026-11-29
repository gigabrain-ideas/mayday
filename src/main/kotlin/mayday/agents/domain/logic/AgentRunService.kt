package mayday.agents.domain.logic

import org.springframework.context.annotation.Lazy

import mayday.shared.domain.logic.SecretBox

import mayday.identity.ports.primary.Identity

import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentConfig
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.ClaimedRun
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.model.TriggerEvent
import mayday.agents.ports.primary.AgentRuns
import mayday.agents.ports.primary.Agents
import mayday.agents.ports.secondary.AgentRepository
import mayday.agents.ports.secondary.RunRepository
import mayday.alerting.domain.model.Alert
import mayday.alerting.ports.secondary.AlertAutomation
import mayday.alerting.ports.secondary.RunbookCoverage
import mayday.audit.domain.logic.record
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.ports.primary.AuditTrail
import mayday.identity.domain.logic.Access
import mayday.identity.domain.logic.audit
import mayday.identity.domain.model.AgentIdentity
import mayday.identity.domain.model.DelegatedRun
import mayday.identity.domain.model.Principal
import mayday.identity.ports.secondary.AgentIdentityLookup
import mayday.policy.domain.model.Keys
import mayday.policy.ports.primary.PolicyReader
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.ports.primary.Runbooks
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Unavailable
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration

@Service
class AgentRunService(
    private val agents: AgentRepository,
    private val runs: RunRepository,
    private val configs: Agents,
    private val ledger: RunLedger,
    private val subjects: RunSubjects,
    private val executor: RunExecutor,
    private val pause: BudgetPause,
    private val policy: PolicyReader,
    private val runbooks: Runbooks,
    private val clock: Clock,
    private val audit: AuditTrail,
    @Lazy private val identity: Identity,
    private val box: SecretBox,
) : AgentRuns, AgentIdentityLookup, AlertAutomation, RunbookCoverage {
    override suspend fun find(agentId: String): AgentIdentity? =
        agents.get(agentId)?.let { AgentIdentity(it.id, it.name, it.role, it.enabled) }

    override suspend fun byClientId(clientId: String): AgentIdentity? =
        agents.byClientId(clientId)?.let { AgentIdentity(it.id, it.name, it.role, it.enabled) }

    override suspend fun delegatedRun(delegationId: String): DelegatedRun? {
        val run = runs.byDelegation(delegationId)?.takeIf { it.status.active } ?: return null
        return DelegatedRun(run.id, find(run.agentId) ?: return null, run.onBehalfOf ?: return null)
    }

    override suspend fun runsFor(by: Principal, subjectId: String): List<AgentRun> = Access.requireRead(by).let { runs.bySubject(subjectId).sortedByDescending { it.createdAt } }

    override suspend fun recentRuns(by: Principal, limit: Int) = Access.requireRead(by).let { runs.recent(limit.coerceIn(1, 200)) }

    override suspend fun run(by: Principal, id: String): AgentRun = Access.requireRead(by).let { runs.get(id) ?: throw NotFound("Agent run") }

    override suspend fun trigger(by: Principal, action: AgentAction, subjectKind: SubjectKind, subjectRef: String, agentId: String?, prompt: String): AgentRun {
        Access.requireWrite(by)
        val user = by.user ?: throw Forbidden("Only a person can start an agent manually")
        if (by.isDelegated) throw Forbidden("An agent cannot start another agent")
        val agent = if (agentId.isNullOrBlank()) {
            configs.eligible(action).firstOrNull()?.let { agents.get(it.id) }
                ?: throw Unavailable("No agent can ${action.label.lowercase()}. Configure the LLM provider or an external agent.")
        } else {
            agents.get(agentId) ?: throw NotFound("Agent")
        }
        if (!agent.enabled) throw Conflict("${agent.name} is disabled")
        if (action !in agent.actions) throw Invalid("${agent.name} does not support '${action.label}'")
        if (agent.kind == AgentKind.INTERNAL) {
            if (!configs.internalReady()) throw Unavailable("Configure the LLM provider to use the built-in agent")
            pause.current()?.let { throw Unavailable("The AI gateway budget of ${agent.name} is used up. Try again after ${it.until} or use another agent.") }
        }
        val subject = subjects.of(by, subjectKind, subjectRef)
        val run = AgentRun(
            id = Ids.new(),
            agentId = agent.id,
            agentName = agent.name,
            action = action,
            subjectKind = subjectKind,
            subjectId = subject.id,
            subjectLabel = subject.label,
            trigger = RunTrigger.MANUAL,
            requestedBy = by.actor,
            onBehalfOf = user.id,
            prompt = prompt.take(8000),
            requiresApproval = subjects.approvalRequired(action, subject.teamIds),
            createdAt = clock.instant(),
        ).let { delegated(by, agent, it) }
        runs.save(run, null)
        audit.record(AuditCategory.AGENT, "run.started", by.audit(), run.target(), run.auditDetails())
        subjects.note(run, "${by.actor.name} started ${agent.name}: ${action.label}.")
        executor.start(agent, run)
        return runs.get(run.id) ?: run
    }

    /** An external agent acts for the person who starts it: the identity provider exchanges the person's token for one with fewer scopes. */
    private suspend fun delegated(by: Principal, agent: AgentConfig, run: AgentRun): AgentRun {
        if (agent.kind != AgentKind.EXTERNAL) return run
        val delegation = identity.delegate(by, AgentIdentity(agent.id, agent.name, agent.role, agent.enabled), run.id, Principal.DELEGATED) ?: return run
        return run.copy(delegationId = delegation.id, delegatedTokenSealed = box.seal(delegation.token))
    }

    /** Returns at once. Alert ingestion and incident creation never wait for agents. */
    override suspend fun onAlertCreated(alert: Alert) =
        executor.background("agent.alert_triggers", mapOf("mayday.alert.id" to alert.id)) { startTriggered(alert) }

    override suspend fun claim(by: Principal, limit: Int): List<ClaimedRun> {
        if (!by.isAgent || by.isDelegated) throw Forbidden("Only an agent identity can claim runs")
        val agent = agents.get(by.actor.id) ?: throw NotFound("Agent")
        return runs.claim(agent.id, limit.coerceIn(1, 50), clock.instant()).map {
            ledger.publish(it)
            audit.record(AuditCategory.AGENT, "run.claimed", by.audit(), it.target(), it.auditDetails())
            ClaimedRun(it, executor.delegatedToken(it), subjects.snapshot(it))
        }
    }

    override suspend fun complete(by: Principal, runId: String, success: Boolean, output: String, error: String): AgentRun {
        if (!by.isAgent) throw Forbidden("Only the agent that owns the run can complete it")
        ownActiveRun(by, runId)
        return ledger.finish(runId, if (success) RunStatus.SUCCEEDED else RunStatus.FAILED, output, error, by.audit())
    }

    override suspend fun progress(by: Principal, runId: String, text: String): AgentRun {
        val run = ownActiveRun(by, runId)
        val next = ledger.transition(runId) { it.copy(status = RunStatus.RUNNING, startedAt = it.startedAt ?: clock.instant()) }
        if (text.isNotBlank()) subjects.note(run, text.trim(), Actor(ActorKind.AGENT, run.agentId, run.agentName, run.onBehalfOf))
        return next
    }

    override suspend fun cancel(by: Principal, runId: String): AgentRun {
        Access.requireWrite(by)
        val run = runs.get(runId) ?: throw NotFound("Agent run")
        if (run.status.terminal) return run
        return ledger.finish(runId, RunStatus.CANCELLED, run.output, "Cancelled by ${by.actor.name}", by.audit())
    }

    override suspend fun approve(by: Principal, runId: String): AgentRun {
        val run = awaitingDecision(by, runId)
        val done = ledger.transition(runId) { decided(it).copy(status = RunStatus.SUCCEEDED, approvedBy = by.actor, approvedAt = clock.instant(), finishedAt = clock.instant()) }
        audit.record(AuditCategory.AGENT, "run.approved", by.audit(), done.target(), done.auditDetails())
        subjects.note(done, "${by.actor.name} approved the patch of ${run.agentName}.", by.actor)
        return done
    }

    override suspend fun reject(by: Principal, runId: String, reason: String): AgentRun {
        val run = awaitingDecision(by, runId)
        val why = reason.trim().take(2000)
        val done = ledger.transition(runId) { decided(it).copy(status = RunStatus.REJECTED, error = "Rejected by ${by.actor.name}: $why".take(4000), finishedAt = clock.instant()) }
        audit.record(AuditCategory.AGENT, "run.rejected", by.audit(), done.target(), done.auditDetails() + ("reason" to why))
        subjects.note(done, "${by.actor.name} rejected the patch of ${run.agentName}: $why", by.actor)
        return done
    }

    override suspend fun reapStale(maxAge: Duration) {
        val limit = clock.instant().minus(maxAge)
        runs.active().filter { (it.startedAt ?: it.createdAt).isBefore(limit) }.forEach {
            ledger.finish(it.id, RunStatus.FAILED, it.output, "The agent did not report a result in time", AuditActor.system)
        }
    }

    /**
     * An automated agent resolves [alert] with no person: only an active run of that agent, started by this alert, whose runbook is still
     * approved, covers the alert and allows `resolve_alert`.
     */
    override suspend fun runbookFor(alert: Alert, agent: Actor): String? {
        if (!agent.automated) return null
        val candidates = runs.bySubject(alert.id) + (alert.incidentId?.let { runs.bySubject(it) } ?: emptyList())
        return candidates.asSequence()
            .filter { it.agentId == agent.id && it.alertId == alert.id && it.status.active && it.runbookId != null && it.raisedAt == null }
            .firstNotNullOfOrNull { run -> subjects.followed(run)?.takeIf { Runbook.RESOLVE in it.allowedTools }?.id }
    }

    private suspend fun startTriggered(alert: Alert) {
        val alertTeams = listOf(alert.teamId)
        val autonomous = policy.bool(Keys.AGENT_AUTO_REMEDIATION, alertTeams)
        val runbook = if (autonomous) runCatching { runbooks.matchFor(alert) }.getOrNull() else null
        for (agent in agents.list()) {
            if (!agent.enabled) continue
            if (agent.kind == AgentKind.INTERNAL && (!configs.internalReady() || pause.current() != null)) continue
            for (t in agent.triggers) {
                if (!t.fires(alert)) continue
                val allowed = if (t.action.writes) autonomous else policy.bool(Keys.AGENT_AUTO_ANALYSIS, alertTeams)
                if (allowed) startAutomatic(agent, t, alert, runbook)
            }
        }
    }

    private fun AgentTrigger.fires(alert: Alert) =
        event == TriggerEvent.ALERT_CREATED && alert.severity.atLeast(minSeverity) && (teamIds.isEmpty() || alert.teamId in teamIds)

    private suspend fun startAutomatic(agent: AgentConfig, t: AgentTrigger, alert: Alert, runbook: Runbook?) {
        val (kind, ref) = alert.incidentId?.let { SubjectKind.INCIDENT to it } ?: (SubjectKind.ALERT to alert.id)
        val subject = subjects.of(Principal.system, kind, ref)
        val run = AgentRun(
            id = Ids.new(),
            agentId = agent.id,
            agentName = agent.name,
            action = t.action,
            subjectKind = kind,
            subjectId = subject.id,
            subjectLabel = subject.label,
            trigger = RunTrigger.AUTO,
            requestedBy = Actor.system,
            requiresApproval = subjects.approvalRequired(t.action, subject.teamIds),
            createdAt = clock.instant(),
            alertId = alert.id,
            runbookId = runbook?.id,
            runbookTitle = runbook?.title.orEmpty(),
        )
        runs.save(run, null)
        audit.record(AuditCategory.AGENT, "run.started", AuditActor.system, run.target(), run.auditDetails(), listOf(alert.teamId))
        subjects.note(run, "${agent.name} started automatically: ${t.action.label}." + (runbook?.let { " It follows the approved runbook \"${it.title}\"." } ?: ""))
        executor.start(agent, run)
    }

    private suspend fun ownActiveRun(by: Principal, runId: String): AgentRun {
        val run = runs.get(runId) ?: throw NotFound("Agent run")
        if (run.agentId != by.actor.id) throw Forbidden("This run belongs to another agent")
        if (!run.status.active) throw Conflict("The run is already finished")
        return run
    }

    private suspend fun awaitingDecision(by: Principal, runId: String): AgentRun {
        Access.requireWrite(by)
        if (by.user == null || by.isAgent || by.isDelegated) throw Forbidden("Only a person can approve or reject a patch")
        return decided(runs.get(runId) ?: throw NotFound("Agent run"))
    }

    private fun decided(run: AgentRun) = run.takeIf { it.status == RunStatus.AWAITING_APPROVAL } ?: throw Conflict("The run does not wait for approval")
}
