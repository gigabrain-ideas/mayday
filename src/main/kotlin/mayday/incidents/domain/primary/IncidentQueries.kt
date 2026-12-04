package mayday.incidents.domain.primary

import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.TimelineEntry
import mayday.shared.domain.model.Page

/** Reads of incidents and their timelines. They carry no domain rule, so they go straight to storage. */
interface IncidentQueries {
    /** Accepts an id, a key (INC-42) or a number (42). */
    suspend fun get(ref: String): Incident

    suspend fun list(filter: IncidentFilter, cursor: String?, limit: Int): Page<Incident>

    suspend fun timeline(ref: String): List<TimelineEntry>
}
