package mayday.incidents.domain.services

import kotlinx.coroutines.CancellationException
import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.primary.ActivityLog
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.model.Postmortem
import mayday.incidents.domain.model.PostmortemInput
import mayday.incidents.domain.primary.Incidents
import mayday.incidents.domain.secondary.IncidentAlerts
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.organization.domain.model.Principal
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.services.Access
import mayday.organization.domain.services.CanRead
import mayday.organization.domain.services.CanWrite
import mayday.organization.domain.services.caller
import mayday.policy.domain.model.Keys
import mayday.policy.domain.primary.PolicyReader
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.IncidentKey
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Page
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.EventPublisher
import mayday.shared.domain.secondary.SpanScope
import mayday.shared.domain.secondary.Telemetry
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Service
class IncidentService(
    private val incidents: IncidentRepository,
    private val activity: ActivityLog,
    private val directory: Organization,
    private val identity: Identity,
    private val policy: PolicyReader,
    private val events: EventPublisher,
    private val clock: Clock,
    private val telemetry: Telemetry,
    @Lazy private val alerts: IncidentAlerts,
) : Incidents {
    private suspend fun get(id: UUID): Incident = incidents.get(id) ?: throw NotFound("Incident")

    @CanWrite
    override suspend fun declare(input: NewIncident): Incident {
        val by = caller()
        if (!by.opensIncidents) throw Forbidden("An agent declares incidents only on behalf of a person during a run")
        return traced("incident.declare", input, by.actor.kind.name, "manual") { create(by.actor, input, raiseAlerts = true) }
    }

    override suspend fun declareFromAlert(input: NewIncident): Incident =
        traced("incident.declare", input, ActorKind.SYSTEM.name, "alert") {
            create(Actor.system, input, raiseAlerts = false)
        }

    private suspend fun traced(
        name: String,
        input: NewIncident,
        actor: String,
        trigger: String,
        block: suspend () -> Incident,
    ): Incident =
        telemetry.span(
            name,
            mapOf(
                "mayday.incident.severity" to input.severity.name,
                "mayday.actor.kind" to actor,
                "mayday.incident.trigger" to trigger,
            ),
        ) { span ->
            block().also {
                span.set("mayday.incident.id", it.id)
                span.set("mayday.incident.key", it.key)
            }
        }

    private suspend fun create(
        actor: Actor,
        input: NewIncident,
        raiseAlerts: Boolean,
    ): Incident {
        val teams = input.teamIds.distinct().map { directory.team(it).id }
        input.commanderId?.let { requireUser(it) }
        val now = clock.instant()
        val number = incidents.nextNumber()
        val draft =
            Incident(
                id = Ids.new(),
                number = number,
                key = IncidentKey(policy.string(Keys.INCIDENT_PREFIX), number).toString(),
                title = input.title.trim(),
                description = input.description,
                severity = input.severity,
                teamIds = teams,
                commanderId = input.commanderId,
                impactStartedAt = input.impactStartedAt,
                discoveredAt = input.discoveredAt ?: now,
                reportedAt = now,
                postmortemRequired = postmortemRequired(input.severity, teams),
                alertIds = input.alertIds,
                labels = input.labels,
                createdBy = actor,
                createdAt = now,
                updatedAt = now,
            )
        incidents.save(draft.copy(alertIds = emptyList()), null)
        val linked = alerts.link(draft, draft.alertIds)
        val raised = if (raiseAlerts) runCatching { alerts.raiseFor(draft) }.getOrDefault(emptyList()) else emptyList()
        val incident = draft.copy(alertIds = linked + raised.map { it.alertId })
        record(incident, ActivityKind.STATUS, actor, "Incident declared as ${incident.severity} with status ${incident.status}.")
        raised.forEach { record(incident, ActivityKind.ALERT, Actor.system, it.note, mapOf("alertId" to it.alertId.toString())) }
        publish("incident.created", incident)
        if (raised.isNotEmpty()) runCatching { alerts.raised(incident, raised.map { it.alertId }) }
        return incident
    }

    override suspend fun update(
        id: UUID,
        patch: IncidentPatch,
    ): Incident =
        telemetry.span("incident.update", mapOf("mayday.actor.kind" to caller().actor.kind.name)) { span ->
            update(caller(), id, patch, span)
        }

    private suspend fun update(
        by: Principal,
        id: UUID,
        patch: IncidentPatch,
        span: SpanScope,
    ): Incident {
        Access.requireWrite(by)
        val cur = get(id)
        span.set("mayday.incident.id", cur.id)
        span.set("mayday.incident.key", cur.key)
        val now = clock.instant()
        val teams = patch.teamIds?.distinct()?.map { directory.team(it).id } ?: cur.teamIds
        patch.commanderId?.let { requireUser(it) }
        val severity = patch.severity ?: cur.severity
        val status = patch.status ?: cur.status
        val resolvedNow = !status.open && cur.status.open
        val reopened = status.open && !cur.status.open
        val required =
            when {
                patch.postmortemRequired != null -> {
                    if (!patch.postmortemRequired && postmortemRequired(severity, teams)) {
                        throw Invalid("Policy makes a postmortem mandatory for this incident")
                    }
                    patch.postmortemRequired
                }

                else -> {
                    cur.postmortemRequired || postmortemRequired(severity, teams)
                }
            }
        val resolvedAt =
            when {
                resolvedNow -> now
                reopened -> null
                else -> cur.resolvedAt
            }
        val updated =
            cur.copy(
                title = patch.title?.trim() ?: cur.title,
                description = patch.description ?: cur.description,
                severity = severity,
                status = status,
                teamIds = teams,
                commanderId = patch.commanderId ?: cur.commanderId,
                impactStartedAt = patch.impactStartedAt ?: cur.impactStartedAt,
                impactEndedAt = patch.impactEndedAt ?: (if (resolvedNow && cur.impactEndedAt == null) now else cur.impactEndedAt),
                discoveredAt = patch.discoveredAt ?: cur.discoveredAt,
                acknowledgedAt =
                    cur.acknowledgedAt
                        ?: if (patch.status != null && status != IncidentStatus.INVESTIGATING && !by.actor.automated) now else null,
                resolvedAt = resolvedAt,
                labels = patch.labels ?: cur.labels,
                postmortemRequired = required,
                postmortemDueAt =
                    if (required && resolvedAt != null) {
                        cur.postmortemDueAt ?: resolvedAt.plus(Duration.ofDays(policy.int(Keys.POSTMORTEM_DUE_DAYS, teams).toLong()))
                    } else if (resolvedAt == null) {
                        null
                    } else {
                        cur.postmortemDueAt
                    },
                updatedAt = now,
                version = cur.version + 1,
            )
        val expected = patch.version ?: cur.version
        val added = updated.teamIds - cur.teamIds.toSet()
        if (added.isNotEmpty() && expected != cur.version) throw Conflict("The incident changed. Reload and try again.")
        val raised =
            if (added.isEmpty()) {
                emptyList()
            } else {
                runCatching { alerts.raiseForAddedTeams(updated, added, by.actor) }
                    .onFailure {
                        if (it is CancellationException) throw it
                        span.fail("No alerts for the added teams", it)
                    }.getOrDefault(emptyList())
            }
        val next = updated.copy(alertIds = updated.alertIds + raised.map { it.alertId })
        try {
            incidents.save(next, expected)
        } catch (e: Conflict) {
            // A concurrent update won. The new alerts are not linked and nobody was paged: withdraw them so none stays firing.
            if (raised.isNotEmpty()) {
                runCatching {
                    alerts.withdraw(raised.map { it.alertId }, by.actor)
                }.onFailure { span.fail("Raised alerts not withdrawn", it) }
            }
            throw e
        }
        if (next.status != cur.status) {
            span.set("mayday.incident.status.from", cur.status.name)
            span.set("mayday.incident.status.to", next.status.name)
            if (resolvedNow) span.event("incident.resolved")
            if (reopened) span.event("incident.reopened")
        }
        if (next.severity != cur.severity) span.set("mayday.incident.severity", next.severity.name)
        if (next.status != cur.status) {
            record(next, ActivityKind.STATUS, by.actor, "Status changed from ${cur.status} to ${next.status}.")
        } else if (cur.acknowledgedAt == null &&
            next.acknowledgedAt != null
        ) {
            record(next, ActivityKind.STATUS, by.actor, "Incident acknowledged with status ${next.status}.")
        }
        if (next.severity !=
            cur.severity
        ) {
            record(next, ActivityKind.SEVERITY, by.actor, "Severity changed from ${cur.severity} to ${next.severity}.")
        }
        val fields =
            buildList {
                if (next.title != cur.title) add("title")
                if (next.description != cur.description) add("description")
                if (next.teamIds != cur.teamIds) add("responder teams")
                if (next.impactStartedAt != cur.impactStartedAt) add("impact start")
                if (next.impactEndedAt != cur.impactEndedAt && !resolvedNow) add("impact end")
                if (next.discoveredAt != cur.discoveredAt) add("discovery time")
                if (next.commanderId != cur.commanderId) add("commander")
            }
        if (fields.isNotEmpty()) record(next, ActivityKind.FIELD, by.actor, "Updated ${fields.joinToString(", ")}.")
        raised.forEach { record(next, ActivityKind.ALERT, Actor.system, it.note, mapOf("alertId" to it.alertId.toString())) }
        publish("incident.updated", next)
        if (raised.isNotEmpty()) runCatching { alerts.raised(next, raised.map { it.alertId }) }
        if (next.status != cur.status ||
            (cur.acknowledgedAt == null && next.acknowledgedAt != null)
        ) {
            runCatching { alerts.statusChanged(next, by.actor) }
        }
        return next
    }

    @CanWrite
    override suspend fun addEntry(
        id: UUID,
        text: String,
        kind: ActivityKind,
        at: Instant?,
        data: Map<String, String>,
    ): ActivityEntry {
        val by = caller()
        val inc = get(id)
        val effectiveKind = if (by.isAgent && kind == ActivityKind.NOTE) ActivityKind.AGENT else kind
        val e = activity.appendWritten(Subject.incident(inc.id), effectiveKind, by.actor, text, data, inc.teamIds, at)
        publish("incident.timeline", inc)
        return e
    }

    override suspend fun systemEntry(
        incidentId: UUID,
        kind: ActivityKind,
        actor: Actor,
        text: String,
        data: Map<String, String>,
    ) {
        val inc = incidents.get(incidentId) ?: return
        record(inc, kind, actor, text, data)
        publish("incident.timeline", inc)
    }

    override suspend fun linkAlert(
        incidentId: UUID,
        alertId: UUID,
    ) {
        val cur = incidents.get(incidentId) ?: return
        if (alertId in cur.alertIds) return
        val next = cur.copy(alertIds = cur.alertIds + alertId, updatedAt = clock.instant(), version = cur.version + 1)
        incidents.save(next, cur.version)
        publish("incident.updated", next)
    }

    @CanWrite
    override suspend fun savePostmortem(
        id: UUID,
        input: PostmortemInput,
    ): Incident {
        val by = caller()
        val cur = get(id)
        val now = clock.instant()
        val pm = Postmortem.written(input, cur.postmortem, by.actor, now)
        val next =
            cur.copy(
                postmortem = pm,
                updatedAt = now,
                version = cur.version + 1,
            )
        incidents.save(next, cur.version)
        val verb = if (cur.postmortem == null) "created" else "updated"
        record(next, ActivityKind.POSTMORTEM, by.actor, "Postmortem $verb (${pm.status}).")
        publish("incident.updated", next)
        return next
    }

    @CanWrite
    override suspend fun saveResolution(
        id: UUID,
        notes: String,
    ): Incident {
        val by = caller()
        val cur = get(id)
        val next = cur.copy(resolutionNotes = notes, updatedAt = clock.instant(), version = cur.version + 1)
        incidents.save(next, cur.version)
        if (cur.resolutionNotes.isBlank() && notes.isNotBlank()) {
            record(next, ActivityKind.RESOLUTION, by.actor, "Resolution notes added.")
        }
        publish("incident.updated", next)
        return next
    }

    private suspend fun requireUser(commanderId: UUID) {
        if (identity.byIds(listOf(commanderId)).isEmpty()) throw Invalid("The incident commander is not a user of Mayday")
    }

    private suspend fun postmortemRequired(
        severity: Severity,
        teams: List<UUID>,
    ): Boolean {
        val min = policy.severity(Keys.POSTMORTEM_MIN_SEVERITY, teams) ?: return false
        return severity.atLeast(min)
    }

    private suspend fun record(
        inc: Incident,
        kind: ActivityKind,
        actor: Actor,
        text: String,
        data: Map<String, String> = emptyMap(),
    ): ActivityEntry = activity.append(Subject.incident(inc.id), kind, actor, text, data, inc.teamIds)

    private suspend fun publish(
        type: String,
        inc: Incident,
    ) = events.publish(
        DomainEvent(
            type,
            inc.id,
            clock.instant(),
            inc.teamIds,
            mapOf("key" to inc.key, "severity" to inc.severity.name),
            if (type ==
                "incident.timeline"
            ) {
                emptyMap()
            } else {
                mayday.shared.domain.model.listItem(
                    "id" to inc.id.toString(),
                    "key" to inc.key,
                    "number" to inc.number.toString(),
                    "title" to inc.title,
                    "severity" to inc.severity.name,
                    "status" to inc.status.name,
                    "teamIds" to inc.teamIds.joinToString(","),
                    "commanderId" to inc.commanderId?.toString(),
                    "reportedAt" to inc.reportedAt.toString(),
                    "impactStartedAt" to inc.impactStartedAt?.toString(),
                    "resolvedAt" to inc.resolvedAt?.toString(),
                )
            },
        ),
    )
}
