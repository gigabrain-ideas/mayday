package mayday.agents.domain.services

import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.AlertSubject
import mayday.agents.domain.model.IncidentSubject
import mayday.agents.domain.model.RunSubject
import mayday.agents.domain.model.SubjectKind
import mayday.alerting.domain.primary.AlertQueries
import mayday.alerting.domain.primary.Alerts
import mayday.organization.domain.model.Principal
import mayday.organization.domain.services.asCaller
import mayday.incidents.domain.model.EntryKind
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.policy.domain.model.Keys
import mayday.policy.domain.primary.PolicyReader
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.primary.Runbooks
import mayday.shared.domain.model.Actor
import org.springframework.stereotype.Component

/** The incident or alert that a run works on: its data, its timeline notes, and the runbook that the run follows. */
@Component
class RunSubjects(
    private val incidents: Incidents,
    private val alerts: Alerts,
    private val incidentQueries: IncidentQueries,
    private val alertQueries: AlertQueries,
    private val runbooks: Runbooks,
    private val policy: PolicyReader,
) {
    data class Subject(val id: String, val label: String, val teamIds: List<String>)

    suspend fun of(kind: SubjectKind, ref: String): Subject = when (kind) {
        SubjectKind.INCIDENT -> incidentQueries.get(ref).let { Subject(it.id, it.key, it.teamIds) }
        SubjectKind.ALERT -> alertQueries.get(ref).let { Subject(it.id, it.title.take(80), listOf(it.teamId)) }
    }

    suspend fun approvalRequired(action: AgentAction, teams: List<String>) =
        action == AgentAction.PATCH && policy.bool(Keys.AGENT_PATCH_APPROVAL, teams)

    /** Adds [text] to the incident timeline or to the alert updates. */
    suspend fun note(run: AgentRun, text: String, actor: Actor = Actor.system) {
        when (run.subjectKind) {
            SubjectKind.INCIDENT -> incidents.systemEntry(run.subjectId, EntryKind.AGENT, actor, text, mapOf("runId" to run.id))
            SubjectKind.ALERT -> runCatching { asCaller(Principal.system) { alerts.addUpdate(run.subjectId, text) } }
        }
    }

    /** The subject with its data. A runbook run also carries the runbook, so external agents receive the procedure and its allowed tools. */
    suspend fun snapshot(run: AgentRun): RunSubject {
        val runbook = run.runbookId?.let { followed(run) }
        return when (run.subjectKind) {
            SubjectKind.INCIDENT -> {
                val inc = asCaller(Principal.system) { incidentQueries.get(run.subjectId) }
                IncidentSubject(inc, asCaller(Principal.system) { incidentQueries.timeline(inc.id) }.takeLast(200), runbook)
            }
            SubjectKind.ALERT -> AlertSubject(asCaller(Principal.system) { alertQueries.get(run.subjectId) }, runbook)
        }
    }

    /** The runbook of the run, when it is still approved, still covers the alert of the run, and the alert team allows autonomous work. */
    suspend fun followed(run: AgentRun): Runbook? {
        val rb = run.runbookId?.let { runbooks.approved(it) } ?: return null
        val alert = run.alertId?.let { runCatching { asCaller(Principal.system) { alertQueries.get(it) } }.getOrNull() } ?: return null
        if (!policy.bool(Keys.AGENT_AUTO_REMEDIATION, listOf(alert.teamId))) return null
        return rb.takeIf { it.covers(alert) }
    }
}
