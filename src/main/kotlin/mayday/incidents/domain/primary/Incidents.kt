package mayday.incidents.domain.primary

import mayday.identity.domain.model.Principal
import mayday.shared.domain.model.Actor
import java.time.Instant
import mayday.shared.domain.model.Page
import mayday.incidents.domain.model.EntryKind
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.model.Postmortem
import mayday.incidents.domain.model.TimelineEntry

/** Incidents: declare, update, resolve, the timeline and the postmortem. */
interface Incidents {
    /** Accepts an id, a key (INC-42) or a number (42). */
    suspend fun get(by: Principal, ref: String): Incident

    suspend fun list(by: Principal, filter: IncidentFilter, cursor: String?, limit: Int): Page<Incident>

    suspend fun timeline(by: Principal, ref: String): List<TimelineEntry>

    suspend fun declare(by: Principal, input: NewIncident): Incident

    /** Used by the alerting context; the trigger is a policy decision, not a user action. */
    suspend fun declareFromAlert(input: NewIncident): Incident

    suspend fun update(by: Principal, ref: String, patch: IncidentPatch): Incident

    suspend fun addEntry(by: Principal, ref: String, text: String, kind: EntryKind = EntryKind.NOTE, at: Instant? = null, data: Map<String, String> = emptyMap()): TimelineEntry

    suspend fun systemEntry(incidentId: String, kind: EntryKind, actor: Actor, text: String, data: Map<String, String> = emptyMap())

    suspend fun linkAlert(incidentId: String, alertId: String)

    suspend fun savePostmortem(by: Principal, ref: String, pm: Postmortem): Incident

    suspend fun saveResolution(by: Principal, ref: String, notes: String): Incident

    suspend fun saveRunbook(by: Principal, ref: String, title: String, body: String): Incident
}
