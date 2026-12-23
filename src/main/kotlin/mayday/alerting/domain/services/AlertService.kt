package mayday.alerting.domain.services

import kotlinx.coroutines.delay
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertDefinition
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.model.IngestResult
import mayday.alerting.domain.model.safeRunbookUrl
import mayday.alerting.domain.primary.AlertDefinitions
import mayday.alerting.domain.primary.Alerts
import mayday.alerting.domain.secondary.AlertAutomation
import mayday.alerting.domain.secondary.AlertLifecycle
import mayday.alerting.domain.secondary.AlertRepository
import mayday.alerting.domain.secondary.RunbookCoverage
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.primary.ActivityLog
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.model.RaisedAlert
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.incidents.domain.secondary.IncidentAlerts
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.services.Access
import mayday.organization.domain.services.CanRead
import mayday.organization.domain.services.CanWrite
import mayday.organization.domain.services.asCaller
import mayday.organization.domain.services.caller
import mayday.organization.domain.services.callerOrNull
import mayday.policy.domain.model.Keys
import mayday.policy.domain.primary.PolicyReader
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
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
import kotlin.random.Random

@Service
class AlertService(
    private val alerts: AlertRepository,
    private val incidents: Incidents,
    private val incidentQueries: IncidentQueries,
    private val directory: Organization,
    private val policy: PolicyReader,
    private val events: EventPublisher,
    private val clock: Clock,
    private val telemetry: Telemetry,
    private val activity: ActivityLog,
    private val definitions: AlertDefinitions,
    @Lazy private val automation: AlertAutomation,
    @Lazy private val lifecycle: AlertLifecycle,
    @Lazy private val coverage: RunbookCoverage,
) : Alerts,
    IncidentAlerts {
    private val repeats = RepeatThrottle(REPEAT_EVENT_INTERVAL)

    private suspend fun load(id: UUID): Alert = alerts.get(id) ?: throw NotFound("Alert")

    override suspend fun ingest(signal: AlertSignal): IngestResult =
        ingestFrom(signal.copy(source = signal.source.ifBlank { AlertSignal.DEFAULT_SOURCE }))

    private suspend fun ingestFrom(signal: AlertSignal): IngestResult =
        telemetry.span(
            "alert.ingest",
            mapOf(
                "mayday.alert.source" to signal.source,
                "mayday.alert.severity" to signal.severity.name,
                "mayday.alert.status" to signal.status.name,
            ),
        ) { span ->
            ingest(caller(), signal, span).also { r ->
                span.set("mayday.alert.id", r.alert.id)
                span.set("mayday.alert.team_ids", r.alert.teamIds)
                span.set("mayday.alert.count", r.alert.count)
                span.set("mayday.incident.key", r.incidentKey)
            }
        }

    /** A personal token with only ALERTS_INGEST sends alerts for the teams of its owner. Agents, integrations and administrators are not limited. */
    private fun requireIngestTeams(
        by: Principal,
        teams: List<Team>,
    ) {
        val u = by.user ?: return
        if (u.orgRole == OrgRole.ADMIN) return
        if (teams.all { u.teams.containsKey(it.id) || (it.projectId != null && it.projectId in u.projectAdmin) }) return
        throw Forbidden("This token can send alerts only for the teams of its owner")
    }

    /**
     * Concurrent signals with one fingerprint (retries, many replicas) race on the first write of an attempt. The loser reads again
     * and deduplicates, so the signal is never lost and makes no second alert. Every write before an attempt's first one is a read.
     */
    private suspend fun ingest(
        by: Principal,
        signal: AlertSignal,
        span: SpanScope,
    ): IngestResult {
        if (!by.has(TokenScope.ALERTS_INGEST) && !by.has(TokenScope.WRITE)) throw Forbidden("The token cannot send alerts")
        if (signal.title.isBlank()) throw Invalid("Alert title is required")
        val definition = definitions.matchFor(signal)
        definition?.let { span.set("mayday.alert.definition", it.id) }
        val named =
            signal.teamIds.map { directory.team(it) } +
                signal.alertLabels.filter { it.isNotBlank() }.map { directory.teamByAlertLabel(it) }
        val teams =
            named
                .ifEmpty { definition?.teamIds.orEmpty().map { directory.team(it) } }
                .ifEmpty {
                    throw Invalid(
                        "The alert names no team. Set its team label to the alert label of a team, or add an alert definition that matches it.",
                    )
                }.distinctBy { it.id }
        if (!by.has(TokenScope.WRITE)) requireIngestTeams(by, teams)
        val teamIds = teams.map { it.id }
        for (attempt in 1 until INGEST_ATTEMPTS) {
            try {
                return attempt(signal, teamIds, definition, span)
            } catch (_: Conflict) {
                delay(Random.nextLong(1, 5L * attempt + 2))
            }
        }
        return attempt(signal, teamIds, definition, span)
    }

    private suspend fun attempt(
        signal: AlertSignal,
        teamIds: List<UUID>,
        definition: AlertDefinition?,
        span: SpanScope,
    ): IngestResult {
        val now = clock.instant()
        val fp =
            definition?.fingerprint(signal) ?: signal.fingerprint?.takeIf { it.isNotBlank() }
                ?: alertFingerprint(signal.source, signal.title, teamIds, signal.labels)
        val window = Duration.ofMinutes(policy.int(Keys.ALERT_DEDUP_MINUTES, teamIds).toLong())
        val latest = alerts.latestByFingerprint(teamIds, fp)
        val active = latest?.takeIf { it.status != AlertStatus.RESOLVED }
        val sourceActor = Actor.System(signal.source, signal.source)

        if (signal.status == AlertStatus.RESOLVED) {
            span.set(OUTCOME, "resolved")
            if (active != null) return IngestResult(resolveInternal(active, sourceActor, "Resolved by ${signal.source}."), false)
            if (latest != null &&
                latest.waitsForHuman
            ) {
                return IngestResult(confirmResolve(latest, sourceActor, "${signal.source} confirms the resolve."), false)
            }
            return IngestResult(
                latest ?: resolveInternal(createAlert(signal, fp, teamIds, now), sourceActor, "Resolved by ${signal.source}."),
                latest == null,
            )
        }

        val flapping = latest?.takeIf { it.status == AlertStatus.RESOLVED && it.resolvedAt?.plus(window)?.isAfter(now) == true }
        val target = active ?: flapping
        if (target != null) {
            val reopened = target.status == AlertStatus.RESOLVED
            val next =
                target.copy(
                    status = if (reopened) AlertStatus.FIRING else target.status,
                    resolvedAt = if (reopened) null else target.resolvedAt,
                    resolvedBy = if (reopened) null else target.resolvedBy,
                    resolvedUnderRunbook = if (reopened) null else target.resolvedUnderRunbook,
                    lastSeenAt = now,
                    count = target.count + 1,
                    severity = if (signal.severity.rank < target.severity.rank) signal.severity else target.severity,
                    labels = target.labels + signal.labels,
                    runbookUrl = signal.safeRunbookUrl ?: target.runbookUrl,
                    version = target.version + 1,
                )
            alerts.save(next, target.version)
            span.set(OUTCOME, if (reopened) "reopened" else "deduplicated")
            if (reopened) note(next, ActivityKind.STATUS, sourceActor, "Firing again.")
            if (reopened) next.incidentId?.let { incidentTimeline(it, sourceActor, "Alert firing again: ${next.title}") }
            // One save raises the severity, so only one of many concurrent signals gets here with a raise.
            val raised = next.severity != target.severity
            val opened = if (raised && next.incidentId == null) openIncident(next, target.severity) else null
            val result = opened?.alert ?: next
            if (reopened || raised || repeats.due(next.id, now)) publish("alert.updated", result)
            val worse = raised && result.status == AlertStatus.FIRING
            if (reopened) {
                runCatching { lifecycle.opened(result) }
            } else if (worse) {
                runCatching { lifecycle.severityRaised(result, target.severity) }
            }
            if (worse) runCatching { automation.onSeverityRaised(result.copy(severity = next.severity), target.severity) }
            return IngestResult(result, false, opened?.incidentKey)
        }

        val created = createAlert(signal, fp, teamIds, now)
        span.set(OUTCOME, "created")
        val opened = openIncident(created, null)
        val result = opened?.alert ?: created
        publish("alert.created", result)
        runCatching { lifecycle.opened(result) }
        // A concurrent signal that raises the severity starts the triggers of the higher severity itself.
        runCatching { automation.onAlertCreated(result.copy(severity = created.severity)) }
        return IngestResult(result, true, opened?.incidentKey)
    }

    private class Opened(
        val alert: Alert,
        val incidentKey: String,
    )

    /** Opens an incident when [alert] has the severity of the policy and did not have it [before]. Null when no incident opens. */
    private suspend fun openIncident(
        alert: Alert,
        before: Severity?,
    ): Opened? {
        val threshold = policy.severity(Keys.ALERT_AUTO_INCIDENT_SEVERITY, alert.teamIds) ?: return null
        if (!alert.severity.atLeast(threshold) || before?.atLeast(threshold) == true || !caller().opensIncidents) return null
        val inc =
            incidents.declareFromAlert(
                NewIncident(
                    title = alert.title,
                    description = alert.description,
                    severity = alert.severity,
                    teamIds = alert.teamIds,
                    discoveredAt = alert.lastSeenAt,
                    impactStartedAt = alert.lastSeenAt,
                    labels = alert.labels,
                    alertIds = listOf(alert.id),
                ),
            )
        incidents.systemEntry(
            inc.id,
            ActivityKind.ALERT,
            Actor.system,
            "Alert from ${alert.source}: ${alert.title}",
            mapOf("alertId" to alert.id.toString()),
        )
        return Opened(alerts.get(alert.id) ?: alert, inc.key)
    }

    override suspend fun link(
        incident: Incident,
        alertIds: List<UUID>,
    ): List<UUID> = alertIds.distinct().filter { alerts.get(it) != null }.onEach { linkNew(it, incident.id) }

    /** A concurrent signal may count a new alert before its incident is linked, so the link reads the alert again on a conflict. */
    private suspend fun linkNew(
        id: UUID,
        incidentId: UUID,
    ): Alert {
        repeat(INGEST_ATTEMPTS) {
            val cur = alerts.get(id) ?: throw NotFound("Alert")
            val next = cur.copy(incidentId = incidentId, version = cur.version + 1)
            try {
                alerts.save(next, cur.version)
                return next
            } catch (_: Conflict) {
                delay(Random.nextLong(1, 10))
            }
        }
        throw Conflict("The alert changed. Reload and try again.")
    }

    /** One alert for each responder team, linked to the incident. Escalation pages as for any new alert. No agent automation: the incident already starts agent work. */
    override suspend fun raiseFor(incident: Incident): List<RaisedAlert> =
        telemetry.span("alert.raise_for_incident", mapOf("mayday.incident.id" to incident.id)) { span ->
            incident.teamIds.mapNotNull { teamId ->
                runCatching {
                    raiseOne(
                        incident,
                        teamId,
                        incident.createdBy,
                    )
                }.onFailure { span.fail("No alert for team $teamId", it) }.getOrNull()
            }
        }

    /**
     * A team added to an open incident gets an alert only while nobody is on the incident: the incident is not acknowledged and none of its alerts is.
     * When somebody already works on it, the added teams are not paged. A team that already has a linked alert gets no second one.
     */
    override suspend fun raiseForAddedTeams(
        incident: Incident,
        teamIds: List<UUID>,
        actor: Actor,
    ): List<RaisedAlert> =
        telemetry.span("alert.raise_for_added_teams", mapOf("mayday.incident.id" to incident.id)) { span ->
            val linked = incident.alertIds.mapNotNull { alerts.get(it) }
            val somebodyOnIt = incident.acknowledgedAt != null || linked.any { it.status == AlertStatus.ACKNOWLEDGED && !it.waitsForHuman }
            span.set("mayday.incident.acknowledged", somebodyOnIt.toString())
            if (somebodyOnIt || !incident.status.open) {
                emptyList()
            } else {
                val covered = linked.flatMap { it.teamIds }.toSet()
                teamIds.filterNot { it in covered }.mapNotNull { teamId ->
                    runCatching { raiseOne(incident, teamId, actor) }.onFailure { span.fail("No alert for team $teamId", it) }.getOrNull()
                }
            }
        }

    private suspend fun raiseOne(
        incident: Incident,
        teamId: UUID,
        actor: Actor,
    ): RaisedAlert {
        val now = clock.instant()
        val team = directory.team(teamId).name
        val a =
            Alert(
                id = Ids.new(),
                fingerprint = "incident:${incident.id}:$teamId",
                source = INCIDENT_SOURCE,
                title = "${incident.key}: ${incident.title}",
                description = incident.description,
                severity = incident.severity,
                teamIds = listOf(teamId),
                labels = mapOf("incident" to incident.key),
                incidentId = incident.id,
                firstSeenAt = now,
                lastSeenAt = now,
            )
        alerts.save(a, null)
        note(a, ActivityKind.ALERT, actor, "Raised for incident ${incident.key}.")
        return RaisedAlert(a.id, "Alert raised for $team: ${a.title}")
    }

    override suspend fun withdraw(
        alertIds: List<UUID>,
        actor: Actor,
    ) {
        for (id in alertIds) {
            val a = alerts.get(id)?.takeIf { it.source == INCIDENT_SOURCE && it.status != AlertStatus.RESOLVED } ?: continue
            val now = clock.instant()
            alerts.save(a.copy(status = AlertStatus.RESOLVED, resolvedAt = now, incidentId = null, version = a.version + 1), a.version)
            note(a, ActivityKind.STATUS, actor, "Withdrawn: the incident update that raised this alert did not save.")
        }
    }

    override suspend fun raised(
        incident: Incident,
        alertIds: List<UUID>,
    ) {
        for (id in alertIds) {
            val a = alerts.get(id) ?: continue
            publish("alert.created", a)
            runCatching { lifecycle.opened(a) }
        }
    }

    override suspend fun statusChanged(
        incident: Incident,
        actor: Actor,
    ) {
        if (incident.status == IncidentStatus.INVESTIGATING) return
        for (id in incident.alertIds) {
            val a = alerts.get(id)?.takeIf { it.source == INCIDENT_SOURCE && it.labels["incident"] == incident.key } ?: continue
            when {
                !incident.status.open && a.status != AlertStatus.RESOLVED -> {
                    resolveInternal(
                        a,
                        actor,
                        "Incident ${incident.key} is ${incident.status.name.lowercase()}.",
                    )
                }

                acknowledgeable(a, actor) -> {
                    acknowledgeInternal(a, actor)
                }
            }
        }
    }

    private suspend fun createAlert(
        signal: AlertSignal,
        fp: String,
        teamIds: List<UUID>,
        now: Instant,
    ): Alert {
        val a =
            Alert(
                id = Ids.new(),
                fingerprint = fp,
                source = signal.source,
                title = signal.title.trim(),
                description = signal.description,
                severity = signal.severity,
                teamIds = teamIds,
                labels = signal.labels,
                externalUrl = signal.externalUrl,
                runbookUrl = signal.safeRunbookUrl,
                firstSeenAt = now,
                lastSeenAt = now,
            )
        alerts.save(a, null)
        note(a, ActivityKind.ALERT, callerOrNull()?.actor ?: Actor.system, "Alert from ${a.source}.")
        return a
    }

    @CanWrite
    override suspend fun acknowledge(id: UUID): Alert {
        val by = caller()
        val cur = load(id)
        if (!acknowledgeable(cur, by.actor)) return cur
        return acknowledgeInternal(cur, by.actor)
    }

    /** A firing alert, or one that waits for a person and that a person now takes over. */
    private fun acknowledgeable(
        a: Alert,
        actor: Actor,
    ) = a.status == AlertStatus.FIRING || (a.waitsForHuman && !actor.automated)

    /** On a resolve that waits for a person, the acknowledgement confirms the resolve: the alert stays RESOLVED. */
    private suspend fun acknowledgeInternal(
        cur: Alert,
        actor: Actor,
    ): Alert {
        val next =
            cur.copy(
                status = if (cur.status == AlertStatus.RESOLVED) AlertStatus.RESOLVED else AlertStatus.ACKNOWLEDGED,
                acknowledgedBy = actor,
                version = cur.version + 1,
            )
        alerts.save(next, cur.version)
        note(next, ActivityKind.ACKNOWLEDGED, actor, "Acknowledged.")
        publish("alert.updated", next)
        if (!actor.automated) runCatching { lifecycle.closed(next) }
        return next
    }

    @CanWrite
    override suspend fun resolve(
        id: UUID,
        note: String,
    ): Alert {
        val by = caller()
        val cur = load(id)
        if (cur.status == AlertStatus.RESOLVED) {
            return if (cur.waitsForHuman &&
                !by.actor.automated
            ) {
                confirmResolve(cur, by.actor, note.ifBlank { "Resolve confirmed." })
            } else {
                cur
            }
        }
        return resolveInternal(cur, by.actor, note.ifBlank { "Resolved." })
    }

    /**
     * A resolve by an automated agent stops paging only when the agent follows an approved runbook that covers the alert.
     * Otherwise the alert is RESOLVED, but paging goes on until a person acknowledges or the monitoring source resolves it.
     */
    private suspend fun resolveInternal(
        cur: Alert,
        actor: Actor,
        text: String,
    ): Alert {
        val now = clock.instant()
        val runbook = if (actor.automated) runCatching { coverage.runbookFor(cur, actor) }.getOrNull() else null
        val waiting = actor.automated && runbook == null && cur.acknowledgedBy?.automated != false
        val next =
            cur.copy(
                status = AlertStatus.RESOLVED,
                resolvedAt = now,
                resolvedBy = actor,
                resolvedUnderRunbook = runbook,
                version = cur.version + 1,
            )
        alerts.save(next, cur.version)
        note(next, ActivityKind.RESOLUTION, actor, text, runbook?.let { mapOf("runbookId" to it.toString()) } ?: emptyMap())
        if (runbook !=
            null
        ) {
            note(next, ActivityKind.RESOLUTION, Actor.system, "Resolved under an approved runbook. No person must confirm.")
        }
        if (waiting) {
            note(
                next,
                ActivityKind.RESOLUTION,
                Actor.system,
                "No approved runbook covers this resolve. Paging goes on until a person acknowledges.",
            )
        }
        next.incidentId?.let { incidentTimeline(it, actor, "Alert resolved: ${next.title}") }
        publish("alert.updated", next)
        if (!next.waitsForHuman) runCatching { lifecycle.closed(next) }
        return next
    }

    /** A person or the monitoring source confirms a resolve that waits for a person. Paging stops. */
    private suspend fun confirmResolve(
        cur: Alert,
        actor: Actor,
        text: String,
    ): Alert {
        val next = cur.copy(resolvedBy = actor, version = cur.version + 1)
        alerts.save(next, cur.version)
        note(next, ActivityKind.RESOLUTION, actor, text)
        publish("alert.updated", next)
        runCatching { lifecycle.closed(next) }
        return next
    }

    override suspend fun raiseToHuman(
        id: UUID,
        agent: Actor,
        reason: String,
    ): Alert? {
        repeat(3) {
            val cur = alerts.get(id) ?: return null
            val next =
                cur.copy(
                    resolvedUnderRunbook = null,
                    version = cur.version + 1,
                )
            try {
                alerts.save(next, cur.version)
            } catch (_: Conflict) {
                return@repeat
            }
            note(next, ActivityKind.AGENT, agent, "Raised to a person: ${reason.take(1000)}")
            next.incidentId?.let { incidentTimeline(it, agent, "${agent.name} raised the alert to a person: ${reason.take(500)}") }
            publish("alert.updated", next)
            runCatching { lifecycle.needsHuman(next) }
            return next
        }
        return null
    }

    @CanWrite
    override suspend fun addUpdate(
        id: UUID,
        text: String,
    ): Alert {
        val by = caller()
        if (text.isBlank()) throw Invalid("Text is required")
        val cur = load(id)
        val next = cur
        note(next, if (by.isAgent) ActivityKind.AGENT else ActivityKind.NOTE, by.actor, text.trim())
        next.incidentId?.let { incidentTimeline(it, by.actor, "Alert update (${next.title}): ${text.trim()}") }
        publish("alert.updated", next)
        return next
    }

    @CanWrite
    override suspend fun linkIncident(
        id: UUID,
        incidentId: UUID,
    ): Alert {
        val by = caller()
        val cur = load(id)
        val inc = incidentQueries.get(incidentId)
        val next = cur.copy(incidentId = inc.id, version = cur.version + 1)
        alerts.save(next, cur.version)
        incidents.systemEntry(inc.id, ActivityKind.ALERT, by.actor, "Alert linked: ${cur.title}", mapOf("alertId" to cur.id.toString()))
        publish("alert.updated", next)
        return next
    }

    private suspend fun note(
        a: Alert,
        kind: ActivityKind,
        actor: Actor,
        text: String,
        data: Map<String, String> = emptyMap(),
    ) {
        activity.append(Subject.alert(a.id), kind, actor, text, data, a.teamIds)
    }

    private suspend fun incidentTimeline(
        incidentId: UUID,
        actor: Actor,
        text: String,
    ) {
        val inc = runCatching { asCaller(Principal.system) { incidentQueries.get(incidentId) } }.getOrNull() ?: return
        if (policy.bool(Keys.TIMELINE_AUTO, inc.teamIds)) incidents.systemEntry(incidentId, ActivityKind.ALERT, actor, text)
    }

    /** "firing" is the number of firing alerts after the change: one count here, so open browsers need not each ask for it. */
    private suspend fun publish(
        type: String,
        a: Alert,
    ) {
        val firing = alerts.count(AlertFilter(statuses = setOf(AlertStatus.FIRING)))
        events.publish(
            DomainEvent(
                type,
                a.id,
                clock.instant(),
                a.teamIds,
                mapOf(
                    "severity" to a.severity.name,
                    "status" to a.status.name,
                    "firing" to firing.toString(),
                ),
                mayday.shared.domain.model.listItem(
                    "id" to a.id.toString(),
                    "title" to a.title,
                    "severity" to a.severity.name,
                    "status" to a.status.name,
                    "teamIds" to a.teamIds.joinToString(","),
                    "source" to a.source,
                    "count" to a.count.toString(),
                    "firstSeenAt" to a.firstSeenAt.toString(),
                    "lastSeenAt" to a.lastSeenAt.toString(),
                    "incidentId" to a.incidentId?.toString(),
                ),
            ),
        )
    }

    companion object {
        private const val OUTCOME = "mayday.alert.outcome"
        private const val INGEST_ATTEMPTS = 10

        /** A repeat that changes only the count and last-seen time is announced at most once in this interval: noisy sources make every open alert list reload. */
        private val REPEAT_EVENT_INTERVAL: Duration = Duration.ofSeconds(10)
        private const val INCIDENT_SOURCE = "mayday"
    }
}
