package mayday.incidents

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Page
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Ts
import java.time.Instant

@Serializable
enum class IncidentStatus(val open: Boolean) {
    INVESTIGATING(true), IDENTIFIED(true), MONITORING(true), RESOLVED(false), CLOSED(false)
}

@Serializable
enum class PostmortemStatus { DRAFT, IN_REVIEW, PUBLISHED }

@Serializable
data class ActionItem(val text: String, val owner: String = "", val done: Boolean = false)

@Serializable
data class Postmortem(
    val status: PostmortemStatus = PostmortemStatus.DRAFT,
    val summary: String = "",
    val impact: String = "",
    val rootCause: String = "",
    val detection: String = "",
    val resolution: String = "",
    val lessons: String = "",
    val actionItems: List<ActionItem> = emptyList(),
    val updatedBy: Actor? = null,
    val updatedAt: Ts? = null,
)

@Serializable
data class Runbook(
    val title: String,
    val body: String,
    val generatedBy: Actor,
    val createdAt: Ts,
)

@Serializable
data class Incident(
    val id: String,
    val number: Long,
    val key: String,
    val title: String,
    val description: String = "",
    val severity: Severity,
    val status: IncidentStatus = IncidentStatus.INVESTIGATING,
    val teamIds: List<String>,
    val commanderId: String? = null,
    val impactStartedAt: Ts? = null,
    val impactEndedAt: Ts? = null,
    val discoveredAt: Ts? = null,
    val reportedAt: Ts,
    val acknowledgedAt: Ts? = null,
    val resolvedAt: Ts? = null,
    val postmortemRequired: Boolean = false,
    val postmortemDueAt: Ts? = null,
    val postmortem: Postmortem? = null,
    val resolutionNotes: String = "",
    val runbook: Runbook? = null,
    val alertIds: List<String> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val createdBy: Actor,
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
) {
    init {
        if (title.isBlank()) throw Invalid("Title is required")
        if (teamIds.isEmpty()) throw Invalid("At least one responder team is required")
        if (impactStartedAt != null && impactEndedAt != null && impactEndedAt.isBefore(impactStartedAt)) {
            throw Invalid("Impact end must be after impact start")
        }
    }

    val isOpen: Boolean get() = status.open
}

@Serializable
enum class EntryKind { NOTE, STATUS, SEVERITY, FIELD, ALERT, AGENT, POSTMORTEM, RUNBOOK, RESOLUTION }

@Serializable
data class TimelineEntry(
    val id: String,
    val incidentId: String,
    val at: Ts,
    val kind: EntryKind,
    val actor: Actor,
    val text: String,
    val data: Map<String, String> = emptyMap(),
)

data class IncidentFilter(
    val statuses: Set<IncidentStatus> = emptySet(),
    val severities: Set<Severity> = emptySet(),
    val teamIds: Set<String> = emptySet(),
    val query: String? = null,
    val from: Instant? = null,
    val to: Instant? = null,
)

/** Port that the alerting context implements: a declared incident raises alerts for its responder teams, and they follow its status. */
interface IncidentAlerts {
    /** Saves the alerts for a new incident before the incident is saved, so the incident is written once with its links. */
    suspend fun raiseFor(incident: Incident): List<RaisedAlert>

    /**
     * Before an update that adds responder teams is saved: raise alerts for the added teams while nobody is on the incident.
     * Raises none when a person acknowledged the incident or one of its alerts, or when the incident is closed. An acknowledgement by an automated agent does not count.
     */
    suspend fun raiseForAddedTeams(incident: Incident, teamIds: List<String>, actor: Actor): List<RaisedAlert>

    /** When the update that raised alerts fails to save: resolve those alerts. They were never linked or announced. */
    suspend fun withdraw(alertIds: List<String>, actor: Actor)

    /** After the incident is saved: announce the raised alerts and start their escalation. */
    suspend fun raised(incident: Incident, alertIds: List<String>)

    /** After a status change or a human acknowledgement: acknowledge the raised alerts (with the actor of the change), resolve them when the incident closes. */
    suspend fun statusChanged(incident: Incident, actor: Actor)

    companion object {
        val none = object : IncidentAlerts {
            override suspend fun raiseFor(incident: Incident) = emptyList<RaisedAlert>()
            override suspend fun raiseForAddedTeams(incident: Incident, teamIds: List<String>, actor: Actor) = emptyList<RaisedAlert>()
            override suspend fun withdraw(alertIds: List<String>, actor: Actor) = Unit
            override suspend fun raised(incident: Incident, alertIds: List<String>) = Unit
            override suspend fun statusChanged(incident: Incident, actor: Actor) = Unit
        }
    }
}

data class RaisedAlert(val alertId: String, val note: String)

interface IncidentRepository {
    /** Allocate the next monotonic incident number. Never reuses a number. */
    suspend fun nextNumber(): Long
    suspend fun get(id: String): Incident?
    suspend fun byNumber(number: Long): Incident?

    /** Optimistic concurrency: fails with Conflict when the stored version differs from [expectedVersion]. */
    suspend fun save(incident: Incident, expectedVersion: Long?)

    /** Newest first. Cursor is opaque to callers. */
    suspend fun list(filter: IncidentFilter, cursor: String?, limit: Int): Page<Incident>

    /** All incidents reported in [from, to) that match the filter; used for reports. */
    suspend fun scan(filter: IncidentFilter, consumer: (Incident) -> Unit)
}

interface TimelineRepository {
    suspend fun append(entry: TimelineEntry)
    suspend fun list(incidentId: String): List<TimelineEntry>
}

/**
 * The incident list that every open tab reloads, from one [mayday.shared.domain.logic.ListCache]. Only the first page is cached. A save through
 * this repository clears the cache at once; an incident event from another replica clears it when it arrives.
 */
class CachedIncidents(private val inner: IncidentRepository, events: mayday.shared.ports.secondary.EventBus, clock: java.time.Clock) : IncidentRepository by inner {
    private val pages = mayday.shared.domain.logic.ListCache<Pair<IncidentFilter, Int>, mayday.shared.domain.model.Page<Incident>>(clock)

    init {
        events.subscribe { e -> if (e.type.startsWith("incident.") || e.type == mayday.shared.ports.secondary.EventBus.RESYNC) pages.invalidate() }
    }

    override suspend fun save(incident: Incident, expectedVersion: Long?) {
        try { inner.save(incident, expectedVersion) } finally { pages.invalidate() }
    }

    override suspend fun list(filter: IncidentFilter, cursor: String?, limit: Int) =
        if (cursor != null) inner.list(filter, cursor, limit) else pages.get(filter to limit) { inner.list(filter, null, limit) }
}
