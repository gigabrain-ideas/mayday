package mayday.incidents.domain.primary

import mayday.identity.domain.model.Principal
import mayday.incidents.domain.model.EntryKind
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.model.Postmortem
import mayday.incidents.domain.model.TimelineEntry
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Page
import java.time.Instant

/** Incidents: declare, update, resolve, the timeline and the postmortem. */
interface Incidents {
    /** Accepts an id, a key (INC-42) or a number (42). */
    suspend fun get(ref: String): Incident

    suspend fun list(filter: IncidentFilter, cursor: String?, limit: Int): Page<Incident>

    suspend fun timeline(ref: String): List<TimelineEntry>

    suspend fun declare(input: NewIncident): Incident

    /** Used by the alerting context; the trigger is a policy decision, not a user action. */
    suspend fun declareFromAlert(input: NewIncident): Incident

    suspend fun update(ref: String, patch: IncidentPatch): Incident

    suspend fun addEntry(ref: String, text: String, kind: EntryKind = EntryKind.NOTE, at: Instant? = null, data: Map<String, String> = emptyMap()): TimelineEntry

    suspend fun systemEntry(incidentId: String, kind: EntryKind, actor: Actor, text: String, data: Map<String, String> = emptyMap())

    suspend fun linkAlert(incidentId: String, alertId: String)

    suspend fun savePostmortem(ref: String, pm: Postmortem): Incident

    suspend fun saveResolution(ref: String, notes: String): Incident

    suspend fun saveRunbook(ref: String, title: String, body: String): Incident
}
