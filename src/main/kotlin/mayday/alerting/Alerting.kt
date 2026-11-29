package mayday.alerting

import kotlinx.serialization.Serializable
import mayday.directory.ports.primary.Directory
import mayday.identity.Access
import mayday.identity.Principal
import mayday.identity.TokenScope
import mayday.incidents.EntryKind
import mayday.incidents.Incident
import mayday.incidents.IncidentAlerts
import mayday.incidents.IncidentStatus
import mayday.incidents.RaisedAlert
import mayday.incidents.IncidentService
import mayday.incidents.NewIncident
import mayday.policy.domain.model.Keys
import mayday.policy.ports.primary.PolicyReader
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import java.time.Clock
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.logic.Crypto
import mayday.shared.domain.model.DomainEvent
import mayday.shared.ports.secondary.EventPublisher
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Page
import mayday.shared.domain.model.Severity
import mayday.shared.ports.secondary.SpanScope
import mayday.shared.ports.secondary.Telemetry
import mayday.shared.domain.model.Ts
import kotlinx.coroutines.delay
import java.time.Duration
import kotlin.random.Random
import java.time.Instant

@Serializable
enum class AlertStatus { FIRING, ACKNOWLEDGED, RESOLVED }

@Serializable
data class AlertUpdate(val at: Ts, val actor: Actor, val text: String)

@Serializable
data class Alert(
    val id: String,
    val fingerprint: String,
    val source: String,
    val title: String,
    val description: String = "",
    val severity: Severity,
    val status: AlertStatus = AlertStatus.FIRING,
    val teamId: String,
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
    val incidentId: String? = null,
    val firstSeenAt: Ts,
    val lastSeenAt: Ts,
    val count: Long = 1,
    val acknowledgedBy: Actor? = null,
    val resolvedAt: Ts? = null,
    val resolvedBy: Actor? = null,
    /** The approved runbook that an automated agent followed when it resolved the alert. */
    val resolvedUnderRunbook: String? = null,
    val updates: List<AlertUpdate> = emptyList(),
    val version: Long = 1,
)

/**
 * Paging goes on until a person acknowledges: the alert fires, only an automated agent acknowledged it, or an automated agent
 * resolved it with no approved runbook that covers it and no person acknowledged it before.
 */
val Alert.waitsForHuman: Boolean
    get() = when (status) {
        AlertStatus.FIRING -> true
        AlertStatus.ACKNOWLEDGED -> acknowledgedBy?.automated == true
        AlertStatus.RESOLVED -> resolvedBy?.automated == true && resolvedUnderRunbook == null && acknowledgedBy?.automated != false
    }

@Serializable
data class AlertSignal(
    val title: String,
    val severity: Severity = Severity.SEV3,
    val team: String,
    val source: String = "api",
    val fingerprint: String? = null,
    val status: AlertStatus = AlertStatus.FIRING,
    val description: String = "",
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
)

data class AlertFilter(
    val statuses: Set<AlertStatus> = emptySet(),
    val severities: Set<Severity> = emptySet(),
    val teamIds: Set<String> = emptySet(),
    val query: String? = null,
    val from: Instant? = null,
    val to: Instant? = null,
)

interface AlertRepository {
    suspend fun get(id: String): Alert?
    /** The latest alert of [teamId] with [fingerprint]. A fingerprint is unique only within a team. */
    suspend fun latestByFingerprint(teamId: String, fingerprint: String): Alert?
    suspend fun save(alert: Alert, expectedVersion: Long?)
    suspend fun list(filter: AlertFilter, cursor: String?, limit: Int): Page<Alert>
    suspend fun count(filter: AlertFilter): Long

    /** Alerts per team and UTC day of firstSeenAt, and how many of them have an incident. One row per team and day with alerts. */
    suspend fun counts(filter: AlertFilter): List<AlertCount>
}

data class AlertCount(val teamId: String, val day: java.time.LocalDate, val alerts: Int, val withIncident: Int)

/** Port that the agents context implements to react to new alerts. */
interface AlertAutomation {
    suspend fun onAlertCreated(alert: Alert)
}

/** Port that the escalation context implements: an alert starts or stops needing a human. */
interface AlertLifecycle {
    /** A new alert, or a resolved alert that fires again. */
    suspend fun opened(alert: Alert)

    /** A person acknowledged the alert, or it was resolved and no person must confirm the resolve. */
    suspend fun closed(alert: Alert)

    /** An agent raised the alert to a person: paging starts when it does not go on already, at any severity. */
    suspend fun needsHuman(alert: Alert) = Unit

    companion object {
        val none = object : AlertLifecycle {
            override suspend fun opened(alert: Alert) = Unit
            override suspend fun closed(alert: Alert) = Unit
        }
    }
}

/** Port that the agents context implements: the approved runbook that an automated agent follows on this alert and that lets it resolve the alert. */
fun interface RunbookCoverage {
    suspend fun runbookFor(alert: Alert, agent: Actor): String?

    companion object {
        val none = RunbookCoverage { _, _ -> null }
    }
}

@Serializable
data class IngestResult(val alert: Alert, val created: Boolean, val incidentKey: String? = null)

class AlertService(
    private val alerts: AlertRepository,
    private val incidents: IncidentService,
    private val directory: Directory,
    private val policy: PolicyReader,
    private val events: EventPublisher,
    private val clock: Clock,
    private val telemetry: Telemetry = Telemetry.noop,
) : IncidentAlerts {
    @Volatile var automation: AlertAutomation = object : AlertAutomation { override suspend fun onAlertCreated(alert: Alert) = Unit }
    @Volatile var lifecycle: AlertLifecycle = AlertLifecycle.none
    @Volatile var coverage: RunbookCoverage = RunbookCoverage.none
    private val repeats = RepeatThrottle(REPEAT_EVENT_INTERVAL)

    suspend fun get(by: Principal, id: String): Alert = Access.requireRead(by).let { alerts.get(id) ?: throw NotFound("Alert") }

    suspend fun list(by: Principal, filter: AlertFilter, cursor: String?, limit: Int) =
        Access.requireRead(by).let { alerts.list(filter, cursor, limit.coerceIn(1, 200)) }

    suspend fun count(by: Principal, filter: AlertFilter): Long = Access.requireRead(by).let { alerts.count(filter) }

    suspend fun ingest(by: Principal, signal: AlertSignal): IngestResult = kotlinx.coroutines.withContext(mayday.shared.domain.model.CriticalWork) {
        telemetry.span("alert.ingest", mapOf("mayday.alert.source" to signal.source, "mayday.alert.severity" to signal.severity.name, "mayday.alert.status" to signal.status.name)) { span ->
            ingest(by, signal, span).also { r ->
                span.set("mayday.alert.id", r.alert.id)
                span.set("mayday.alert.team_id", r.alert.teamId)
                span.set("mayday.alert.count", r.alert.count)
                span.set("mayday.incident.key", r.incidentKey)
            }
        }
    }

    /** A token with only ALERTS_INGEST sends alerts for the teams of its owner. Agent tokens and administrators are not limited. */
    private fun requireIngestTeam(by: Principal, teamId: String, projectId: String?) {
        val u = by.user ?: return
        if (u.orgRole == mayday.identity.OrgRole.ADMIN || u.teams.containsKey(teamId) || (projectId != null && projectId in u.projectAdmin)) return
        throw Forbidden("This token can send alerts only for the teams of its owner")
    }

    /**
     * Concurrent signals with one fingerprint (retries, many replicas) race on the first write of an attempt. The loser reads again
     * and deduplicates, so the signal is never lost and makes no second alert. Every write before an attempt's first one is a read.
     */
    private suspend fun ingest(by: Principal, signal: AlertSignal, span: SpanScope): IngestResult {
        if (!by.has(TokenScope.ALERTS_INGEST) && !by.has(TokenScope.WRITE)) throw Forbidden("The token cannot send alerts")
        if (signal.title.isBlank()) throw Invalid("Alert title is required")
        val team = directory.team(signal.team)
        if (!by.has(TokenScope.WRITE)) requireIngestTeam(by, team.id, team.projectId)
        for (attempt in 1 until INGEST_ATTEMPTS) {
            try {
                return attempt(signal, team.id, span)
            } catch (_: Conflict) {
                delay(Random.nextLong(1, 5L * attempt + 2))
            }
        }
        return attempt(signal, team.id, span)
    }

    private suspend fun attempt(signal: AlertSignal, teamId: String, span: SpanScope): IngestResult {
        val now = clock.instant()
        val fp = signal.fingerprint?.takeIf { it.isNotBlank() } ?: fingerprint(signal.source, signal.title, teamId, signal.labels)
        val window = Duration.ofMinutes(policy.int(Keys.ALERT_DEDUP_MINUTES, listOf(teamId)).toLong())
        val latest = alerts.latestByFingerprint(teamId, fp)
        val active = latest?.takeIf { it.status != AlertStatus.RESOLVED }
        val sourceActor = Actor(ActorKind.SYSTEM, signal.source, signal.source)

        if (signal.status == AlertStatus.RESOLVED) {
            span.set(OUTCOME, "resolved")
            if (active != null) return IngestResult(resolveInternal(active, sourceActor, "Resolved by ${signal.source}."), false)
            if (latest != null && latest.waitsForHuman) return IngestResult(confirmResolve(latest, sourceActor, "${signal.source} confirms the resolve."), false)
            return IngestResult(latest ?: resolveInternal(createAlert(signal, fp, teamId, now), sourceActor, "Resolved by ${signal.source}."), latest == null)
        }

        val flapping = latest?.takeIf { it.status == AlertStatus.RESOLVED && it.resolvedAt?.plus(window)?.isAfter(now) == true }
        val target = active ?: flapping
        if (target != null) {
            val reopened = target.status == AlertStatus.RESOLVED
            val next = target.copy(
                status = if (reopened) AlertStatus.FIRING else target.status,
                resolvedAt = if (reopened) null else target.resolvedAt,
                resolvedBy = if (reopened) null else target.resolvedBy,
                resolvedUnderRunbook = if (reopened) null else target.resolvedUnderRunbook,
                lastSeenAt = now,
                count = target.count + 1,
                severity = if (signal.severity.rank < target.severity.rank) signal.severity else target.severity,
                labels = target.labels + signal.labels,
                updates = if (reopened) target.updates + AlertUpdate(now, sourceActor, "Firing again.") else target.updates,
                version = target.version + 1,
            )
            alerts.save(next, target.version)
            span.set(OUTCOME, if (reopened) "reopened" else "deduplicated")
            if (reopened) next.incidentId?.let { incidentTimeline(it, sourceActor, "Alert firing again: ${next.title}") }
            if (reopened || next.severity != target.severity || repeats.due(next.id, now)) publish("alert.updated", next)
            if (reopened) runCatching { lifecycle.opened(next) }
            return IngestResult(next, false)
        }

        val created = createAlert(signal, fp, teamId, now)
        span.set(OUTCOME, "created")
        var result = created
        var incidentKey: String? = null
        val threshold = policy.severity(Keys.ALERT_AUTO_INCIDENT_SEVERITY, listOf(teamId))
        if (threshold != null && created.severity.atLeast(threshold)) {
            val inc = incidents.declareFromAlert(
                NewIncident(
                    title = created.title,
                    description = created.description,
                    severity = created.severity,
                    teamIds = listOf(teamId),
                    discoveredAt = created.firstSeenAt,
                    impactStartedAt = created.firstSeenAt,
                    labels = created.labels,
                    alertIds = listOf(created.id),
                ),
            )
            result = linkNew(created.id, inc.id)
            incidentKey = inc.key
            incidents.systemEntry(inc.id, EntryKind.ALERT, Actor.system, "Alert from ${created.source}: ${created.title}", mapOf("alertId" to created.id))
        }
        publish("alert.created", result)
        runCatching { lifecycle.opened(result) }
        runCatching { automation.onAlertCreated(result) }
        return IngestResult(result, true, incidentKey)
    }

    /** A concurrent signal may count a new alert before its incident is linked, so the link reads the alert again on a conflict. */
    private suspend fun linkNew(id: String, incidentId: String): Alert {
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
                runCatching { raiseOne(incident, teamId, incident.createdBy) }.onFailure { span.fail("No alert for team $teamId", it) }.getOrNull()
            }
        }

    /**
     * A team added to an open incident gets an alert only while nobody is on the incident: the incident is not acknowledged and none of its alerts is.
     * When somebody already works on it, the added teams are not paged. A team that already has a linked alert gets no second one.
     */
    override suspend fun raiseForAddedTeams(incident: Incident, teamIds: List<String>, actor: Actor): List<RaisedAlert> =
        telemetry.span("alert.raise_for_added_teams", mapOf("mayday.incident.id" to incident.id)) { span ->
            val linked = incident.alertIds.mapNotNull { alerts.get(it) }
            val somebodyOnIt = incident.acknowledgedAt != null || linked.any { it.status == AlertStatus.ACKNOWLEDGED && !it.waitsForHuman }
            span.set("mayday.incident.acknowledged", somebodyOnIt.toString())
            if (somebodyOnIt || !incident.status.open) {
                emptyList()
            } else {
                val covered = linked.map { it.teamId }.toSet()
                teamIds.filterNot { it in covered }.mapNotNull { teamId ->
                    runCatching { raiseOne(incident, teamId, actor) }.onFailure { span.fail("No alert for team $teamId", it) }.getOrNull()
                }
            }
        }

    private suspend fun raiseOne(incident: Incident, teamId: String, actor: Actor): RaisedAlert {
        val now = clock.instant()
        val team = directory.team(teamId).name
        val a = Alert(
            id = Ids.new(),
            fingerprint = "incident:${incident.id}:$teamId",
            source = INCIDENT_SOURCE,
            title = "${incident.key}: ${incident.title}",
            description = incident.description,
            severity = incident.severity,
            teamId = teamId,
            labels = mapOf("incident" to incident.key),
            incidentId = incident.id,
            firstSeenAt = now,
            lastSeenAt = now,
            updates = listOf(AlertUpdate(now, actor, "Raised for incident ${incident.key}.")),
        )
        alerts.save(a, null)
        return RaisedAlert(a.id, "Alert raised for $team: ${a.title}")
    }

    override suspend fun withdraw(alertIds: List<String>, actor: Actor) {
        for (id in alertIds) {
            val a = alerts.get(id)?.takeIf { it.source == INCIDENT_SOURCE && it.status != AlertStatus.RESOLVED } ?: continue
            val now = clock.instant()
            alerts.save(a.copy(status = AlertStatus.RESOLVED, resolvedAt = now, version = a.version + 1,
                updates = a.updates + AlertUpdate(now, actor, "Withdrawn: the incident update that raised this alert did not save.")), a.version)
        }
    }

    override suspend fun raised(incident: Incident, alertIds: List<String>) {
        for (id in alertIds) {
            val a = alerts.get(id) ?: continue
            publish("alert.created", a)
            runCatching { lifecycle.opened(a) }
        }
    }

    override suspend fun statusChanged(incident: Incident, actor: Actor) {
        if (incident.status == IncidentStatus.INVESTIGATING) return
        for (id in incident.alertIds) {
            val a = alerts.get(id)?.takeIf { it.source == INCIDENT_SOURCE && it.labels["incident"] == incident.key } ?: continue
            when {
                !incident.status.open && a.status != AlertStatus.RESOLVED -> resolveInternal(a, actor, "Incident ${incident.key} is ${incident.status.name.lowercase()}.")
                acknowledgeable(a, actor) -> acknowledgeInternal(a, actor)
            }
        }
    }

    private suspend fun createAlert(signal: AlertSignal, fp: String, teamId: String, now: Instant): Alert {
        val a = Alert(
            id = Ids.new(),
            fingerprint = fp,
            source = signal.source.ifBlank { "api" },
            title = signal.title.trim(),
            description = signal.description,
            severity = signal.severity,
            teamId = teamId,
            labels = signal.labels,
            externalUrl = signal.externalUrl,
            firstSeenAt = now,
            lastSeenAt = now,
        )
        alerts.save(a, null)
        return a
    }

    suspend fun acknowledge(by: Principal, id: String): Alert {
        Access.requireWrite(by)
        val cur = get(by, id)
        if (!acknowledgeable(cur, by.actor)) return cur
        return acknowledgeInternal(cur, by.actor)
    }

    /** A firing alert, or one that waits for a person and that a person now takes over. */
    private fun acknowledgeable(a: Alert, actor: Actor) =
        a.status == AlertStatus.FIRING || (a.waitsForHuman && !actor.automated)

    /** On a resolve that waits for a person, the acknowledgement confirms the resolve: the alert stays RESOLVED. */
    private suspend fun acknowledgeInternal(cur: Alert, actor: Actor): Alert {
        val next = cur.copy(
            status = if (cur.status == AlertStatus.RESOLVED) AlertStatus.RESOLVED else AlertStatus.ACKNOWLEDGED,
            acknowledgedBy = actor,
            updates = cur.updates + AlertUpdate(clock.instant(), actor, "Acknowledged."),
            version = cur.version + 1,
        )
        alerts.save(next, cur.version)
        publish("alert.updated", next)
        if (!actor.automated) runCatching { lifecycle.closed(next) }
        return next
    }

    /** A person who resolves an alert that an automated agent resolved confirms that resolve. */
    suspend fun resolve(by: Principal, id: String, note: String = ""): Alert {
        Access.requireWrite(by)
        val cur = get(by, id)
        if (cur.status == AlertStatus.RESOLVED) {
            return if (cur.waitsForHuman && !by.actor.automated) confirmResolve(cur, by.actor, note.ifBlank { "Resolve confirmed." }) else cur
        }
        return resolveInternal(cur, by.actor, note.ifBlank { "Resolved." })
    }

    /**
     * A resolve by an automated agent stops paging only when the agent follows an approved runbook that covers the alert.
     * Otherwise the alert is RESOLVED, but paging goes on until a person acknowledges or the monitoring source resolves it.
     */
    private suspend fun resolveInternal(cur: Alert, actor: Actor, text: String): Alert {
        val now = clock.instant()
        val runbook = if (actor.automated) runCatching { coverage.runbookFor(cur, actor) }.getOrNull() else null
        val waiting = actor.automated && runbook == null && cur.acknowledgedBy?.automated != false
        val notes = buildList {
            add(AlertUpdate(now, actor, text))
            if (runbook != null) add(AlertUpdate(now, Actor.system, "Resolved under an approved runbook. No person must confirm."))
            if (waiting) add(AlertUpdate(now, Actor.system, "No approved runbook covers this resolve. Paging goes on until a person acknowledges."))
        }
        val next = cur.copy(
            status = AlertStatus.RESOLVED,
            resolvedAt = now,
            resolvedBy = actor,
            resolvedUnderRunbook = runbook,
            updates = cur.updates + notes,
            version = cur.version + 1,
        )
        alerts.save(next, cur.version)
        next.incidentId?.let { incidentTimeline(it, actor, "Alert resolved: ${next.title}") }
        publish("alert.updated", next)
        if (!next.waitsForHuman) runCatching { lifecycle.closed(next) }
        return next
    }

    /** A person or the monitoring source confirms a resolve that waits for a person. Paging stops. */
    private suspend fun confirmResolve(cur: Alert, actor: Actor, text: String): Alert {
        val next = cur.copy(resolvedBy = actor, updates = cur.updates + AlertUpdate(clock.instant(), actor, text), version = cur.version + 1)
        alerts.save(next, cur.version)
        publish("alert.updated", next)
        runCatching { lifecycle.closed(next) }
        return next
    }

    /**
     * An agent that follows a runbook raises the alert to a person: it failed, or the case is not in the runbook.
     * A resolve under the runbook then needs a person too. Paging starts when it does not go on already.
     */
    suspend fun raiseToHuman(id: String, agent: Actor, reason: String): Alert? {
        repeat(3) {
            val cur = alerts.get(id) ?: return null
            val next = cur.copy(
                resolvedUnderRunbook = null,
                updates = cur.updates + AlertUpdate(clock.instant(), agent, "Raised to a person: ${reason.take(1000)}"),
                version = cur.version + 1,
            )
            try {
                alerts.save(next, cur.version)
            } catch (_: Conflict) {
                return@repeat
            }
            next.incidentId?.let { incidentTimeline(it, agent, "${agent.name} raised the alert to a person: ${reason.take(500)}") }
            publish("alert.updated", next)
            runCatching { lifecycle.needsHuman(next) }
            return next
        }
        return null
    }

    suspend fun addUpdate(by: Principal, id: String, text: String): Alert {
        Access.requireWrite(by)
        if (text.isBlank()) throw Invalid("Text is required")
        val cur = get(by, id)
        val next = cur.copy(updates = cur.updates + AlertUpdate(clock.instant(), by.actor, text.trim()), version = cur.version + 1)
        alerts.save(next, cur.version)
        next.incidentId?.let { incidentTimeline(it, by.actor, "Alert update (${next.title}): ${text.trim()}") }
        publish("alert.updated", next)
        return next
    }

    suspend fun linkIncident(by: Principal, id: String, incidentRef: String): Alert {
        Access.requireWrite(by)
        val cur = get(by, id)
        val inc = incidents.get(by, incidentRef)
        val next = cur.copy(incidentId = inc.id, version = cur.version + 1)
        alerts.save(next, cur.version)
        incidents.linkAlert(inc.id, cur.id)
        incidents.systemEntry(inc.id, EntryKind.ALERT, by.actor, "Alert linked: ${cur.title}", mapOf("alertId" to cur.id))
        publish("alert.updated", next)
        return next
    }

    private suspend fun incidentTimeline(incidentId: String, actor: Actor, text: String) {
        val inc = runCatching { incidents.get(mayday.identity.Principal.system, incidentId) }.getOrNull() ?: return
        if (policy.bool(Keys.TIMELINE_AUTO, inc.teamIds)) incidents.systemEntry(incidentId, EntryKind.ALERT, actor, text)
    }

    /** "firing" is the number of firing alerts after the change: one count here, so open browsers need not each ask for it. */
    private suspend fun publish(type: String, a: Alert) {
        val firing = alerts.count(AlertFilter(statuses = setOf(AlertStatus.FIRING)))
        events.publish(DomainEvent(type, a.id, clock.instant(), listOf(a.teamId), mapOf("severity" to a.severity.name, "status" to a.status.name, "firing" to firing.toString()),
            mayday.shared.domain.model.listItem("id" to a.id, "title" to a.title, "severity" to a.severity.name, "status" to a.status.name, "teamId" to a.teamId,
                "source" to a.source, "count" to a.count.toString(), "firstSeenAt" to a.firstSeenAt.toString(), "lastSeenAt" to a.lastSeenAt.toString(),
                "incidentId" to a.incidentId)))
    }

    companion object {
        private const val OUTCOME = "mayday.alert.outcome"
        private const val INGEST_ATTEMPTS = 10
        /** A repeat that changes only the count and last-seen time is announced at most once in this interval: noisy sources make every open alert list reload. */
        private val REPEAT_EVENT_INTERVAL: Duration = Duration.ofSeconds(10)
        private const val INCIDENT_SOURCE = "mayday"

        fun fingerprint(source: String, title: String, teamId: String, labels: Map<String, String>): String {
            val canonical = buildString {
                append(source).append('|').append(title).append('|').append(teamId)
                labels.toSortedMap().forEach { (k, v) -> append('|').append(k).append('=').append(v) }
            }
            return Crypto.sha256Hex(canonical).take(32)
        }
    }
}

/** Lets one announcement per key through in each interval. Bounded: old keys are removed when the map grows. */
internal class RepeatThrottle(private val interval: Duration, private val maxKeys: Int = 50_000) {
    private val last = java.util.concurrent.ConcurrentHashMap<String, Instant>()

    fun due(key: String, now: Instant): Boolean {
        if (last.size > maxKeys) last.entries.removeIf { it.value.plus(interval).isBefore(now) }
        var due = false
        last.compute(key) { _, prev -> if (prev == null || !prev.plus(interval).isAfter(now)) { due = true; now } else prev }
        return due
    }
}

/**
 * The alert list that every open tab reloads, from one [mayday.shared.domain.logic.ListCache]. Only the first page is cached. A save through this
 * repository marks it stale at once; an alert event from another replica does when it arrives. Counts are not cached: each event
 * announces the exact number of firing alerts after its change.
 */
class CachedAlerts(private val inner: AlertRepository, events: mayday.shared.ports.secondary.EventBus, clock: java.time.Clock) : AlertRepository by inner {
    private val pages = mayday.shared.domain.logic.ListCache<Pair<AlertFilter, Int>, Page<Alert>>(clock)

    init {
        events.subscribe { e -> if ((e.type.startsWith("alert.") && e.type !in ESCALATION_EVENTS) || e.type == mayday.shared.ports.secondary.EventBus.RESYNC) clear() }
    }

    private fun clear() = pages.invalidate()

    override suspend fun save(alert: Alert, expectedVersion: Long?) {
        try { inner.save(alert, expectedVersion) } finally { clear() }
    }

    override suspend fun list(filter: AlertFilter, cursor: String?, limit: Int): Page<Alert> =
        if (cursor != null) inner.list(filter, cursor, limit) else pages.get(filter to limit) { inner.list(filter, null, limit) }

    private companion object {
        /** Paging changes no alert row, so it keeps the cache. */
        val ESCALATION_EVENTS = setOf("alert.paged", "alert.page_failed", "alert.escalation_exhausted")
    }
}
