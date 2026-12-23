package mayday.agents.domain.services

import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.model.TriggerEvent
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.Agents
import mayday.agents.domain.secondary.AgentRepository
import mayday.agents.domain.secondary.LlmProvider
import mayday.agents.domain.secondary.RunRepository
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.secondary.AlertAutomation
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.history.domain.model.ActivityKind
import mayday.organization.domain.model.AgentIdentity
import mayday.organization.domain.model.Principal
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.services.Access
import mayday.organization.domain.services.CanWrite
import mayday.organization.domain.services.asCaller
import mayday.organization.domain.services.audit
import mayday.organization.domain.services.caller
import mayday.policy.domain.model.Keys
import mayday.policy.domain.primary.PolicyReader
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.primary.Runbooks
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.shared.domain.services.SecretBox
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

/** Invokes agents: a person for an action, or an alert through the triggers of the agents. */
@Service
class AgentInvoker(
    private val agents: AgentRepository,
    private val runs: RunRepository,
    private val configs: Agents,
    private val subjects: RunSubjects,
    private val executor: RunExecutor,
    private val llm: LlmProvider,
    private val policy: PolicyReader,
    private val runbooks: Runbooks,
    private val clock: Clock,
    private val audit: AuditTrail,
    @Lazy private val identity: Identity,
    private val box: SecretBox,
) : AgentInvocation,
    AlertAutomation {
    @CanWrite
    override suspend fun invoke(
        action: AgentAction,
        subjectKind: SubjectKind,
        subjectId: UUID,
        agentId: UUID?,
        prompt: String,
    ): AgentRun {
        val by = caller()
        val user = by.user ?: throw Forbidden("Only a person can invoke an agent")
        if (by.isDelegated) throw Forbidden("An agent cannot invoke another agent")
        val agent =
            if (agentId == null) {
                configs.eligible(action).firstOrNull()?.let { agents.get(it.id) }
                    ?: throw Unavailable(
                        "No agent can ${action.label.lowercase()}. ${llm.unavailable()?.let {
                            "$it "
                        }.orEmpty()}Configure the LLM provider or an external agent.",
                    )
            } else {
                agents.get(agentId) ?: throw NotFound("Agent")
            }
        if (!agent.enabled) throw Conflict("${agent.name} is disabled")
        if (action !in agent.actions) throw Invalid("${agent.name} does not support '${action.label}'")
        if (agent.kind == AgentKind.INTERNAL) llm.unavailable()?.let { throw Unavailable("${agent.name} cannot start: $it") }
        val subject = subjects.of(subjectKind, subjectId)
        val run =
            AgentRun(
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
        subjects.note(run, "${by.actor.name} started ${agent.name}: ${action.label}.", by.actor)
        executor.start(agent, run)
        return runs.get(run.id) ?: run
    }

    /** Returns at once. Alert ingestion and incident creation never wait for agents. */
    override suspend fun onAlertCreated(alert: Alert) =
        executor.background("agent.alert_triggers", mapOf("mayday.alert.id" to alert.id)) { startTriggered(alert, null) }

    /** Starts the triggers that the alert did not reach with its severity before. */
    override suspend fun onSeverityRaised(
        alert: Alert,
        from: Severity,
    ) = executor.background("agent.alert_triggers", mapOf("mayday.alert.id" to alert.id)) { startTriggered(alert, from) }

    /** An external agent acts for the person who invokes it: the identity provider exchanges the token of that person for one with fewer scopes. */
    private suspend fun delegated(
        by: Principal,
        agent: Agent,
        run: AgentRun,
    ): AgentRun {
        if (agent.kind != AgentKind.EXTERNAL) return run
        val delegation =
            identity.delegate(AgentIdentity(agent.id, agent.name, agent.role, agent.enabled), run.id, Principal.DELEGATED) ?: return run
        return run.copy(delegationId = delegation.id, delegatedTokenSealed = box.seal(delegation.token))
    }

    private suspend fun startTriggered(
        alert: Alert,
        before: Severity?,
    ) {
        val alertTeams = alert.teamIds
        val autonomous = policy.bool(Keys.AGENT_AUTO_REMEDIATION, alertTeams)
        val runbook = if (autonomous) runCatching { runbooks.matchFor(alert) }.getOrNull() else null
        for (agent in agents.list()) {
            if (!agent.enabled) continue
            if (agent.kind == AgentKind.INTERNAL && !configs.internalReady()) continue
            for (t in agent.triggers) {
                if (!t.fires(alert) || before?.atLeast(t.minSeverity) == true) continue
                val allowed = if (t.action.writes) autonomous else policy.bool(Keys.AGENT_AUTO_ANALYSIS, alertTeams)
                if (allowed) startAutomatic(agent, t, alert, runbook)
            }
        }
    }

    private fun AgentTrigger.fires(alert: Alert) =
        event == TriggerEvent.ALERT_CREATED && alert.severity.atLeast(minSeverity) &&
            (teamIds.isEmpty() || alert.teamIds.any { it in teamIds })

    private suspend fun startAutomatic(
        agent: Agent,
        t: AgentTrigger,
        alert: Alert,
        runbook: Runbook?,
    ) {
        val (kind, ref) = alert.incidentId?.let { SubjectKind.INCIDENT to it } ?: (SubjectKind.ALERT to alert.id)
        val subject = asCaller(Principal.system) { subjects.of(kind, ref) }
        val run =
            AgentRun(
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
        audit.record(AuditCategory.AGENT, "run.started", AuditActor.system, run.target(), run.auditDetails(), alert.teamIds)
        val agentActor = Actor.Agent(agent.id, agent.name)
        subjects.note(run, "${agent.name} started automatically: ${t.action.label}.", agentActor)
        if (runbook !=
            null
        ) {
            subjects.note(
                run,
                "${agent.name} opened the approved runbook \"${runbook.title}\".",
                agentActor,
                ActivityKind.RUNBOOK_OPENED,
            )
        }
        executor.start(agent, run)
    }
}
