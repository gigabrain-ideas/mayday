package mayday.agents.domain.logic

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.SubjectKind
import mayday.alerting.ports.primary.Alerts
import mayday.identity.domain.model.Principal
import mayday.incidents.domain.model.EntryKind
import mayday.incidents.ports.primary.Incidents
import mayday.policy.domain.model.Keys
import mayday.policy.ports.primary.PolicyReader
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.ports.primary.Runbooks
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.JSON
import org.springframework.stereotype.Component

/** The incident or alert that a run works on: its data, its timeline notes, and the runbook that the run follows. */
@Component
class RunSubjects(
    private val incidents: Incidents,
    private val alerts: Alerts,
    private val runbooks: Runbooks,
    private val policy: PolicyReader,
) {
    data class Subject(val id: String, val label: String, val teamIds: List<String>)

    suspend fun of(by: Principal, kind: SubjectKind, ref: String): Subject = when (kind) {
        SubjectKind.INCIDENT -> incidents.get(by, ref).let { Subject(it.id, it.key, it.teamIds) }
        SubjectKind.ALERT -> alerts.get(by, ref).let { Subject(it.id, it.title.take(80), listOf(it.teamId)) }
    }

    suspend fun approvalRequired(action: AgentAction, teams: List<String>) =
        action == AgentAction.PATCH && policy.bool(Keys.AGENT_PATCH_APPROVAL, teams)

    /** Adds [text] to the incident timeline or to the alert updates. */
    suspend fun note(run: AgentRun, text: String, actor: Actor = Actor.system) {
        when (run.subjectKind) {
            SubjectKind.INCIDENT -> incidents.systemEntry(run.subjectId, EntryKind.AGENT, actor, text, mapOf("runId" to run.id))
            SubjectKind.ALERT -> runCatching { alerts.addUpdate(Principal.system, run.subjectId, text) }
        }
    }

    /** The subject data. A runbook run also carries the runbook, so external agents receive the procedure and its allowed tools. */
    suspend fun snapshot(run: AgentRun): JsonObject {
        val base = data(run)
        val rb = run.runbookId?.let { followed(run) } ?: return base
        return JsonObject(base + ("runbook" to JSON.encodeToJsonElement(rb)))
    }

    /** The runbook of the run, when it is still approved, still covers the alert of the run, and the alert team allows autonomous work. */
    suspend fun followed(run: AgentRun): Runbook? {
        val rb = run.runbookId?.let { runbooks.approved(it) } ?: return null
        val alert = run.alertId?.let { runCatching { alerts.get(Principal.system, it) }.getOrNull() } ?: return null
        if (!policy.bool(Keys.AGENT_AUTO_REMEDIATION, listOf(alert.teamId))) return null
        return rb.takeIf { it.covers(alert) }
    }

    private suspend fun data(run: AgentRun): JsonObject = when (run.subjectKind) {
        SubjectKind.INCIDENT -> {
            val inc = incidents.get(Principal.system, run.subjectId)
            buildJsonObject {
                put("kind", "incident")
                put("incident", JSON.encodeToJsonElement(inc))
                put("timeline", JSON.encodeToJsonElement(incidents.timeline(Principal.system, inc.id).takeLast(200)))
            }
        }
        SubjectKind.ALERT -> buildJsonObject {
            put("kind", "alert")
            put("alert", JSON.encodeToJsonElement(alerts.get(Principal.system, run.subjectId)))
        }
    }
}
