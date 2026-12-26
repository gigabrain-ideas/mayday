package mayday.incidents.domain.primary

import mayday.history.domain.model.Subject
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.shared.domain.model.Page
import java.util.UUID

/** Reads of incidents. The timeline of an incident is its history. They carry no domain rule, so they go straight to storage. */
interface IncidentQueries {
    suspend fun get(id: UUID): Incident

    /** The incident that a caller names by its key (INC-42), its number (42) or its id. */
    suspend fun byRef(ref: String): Incident

    /** The id of the incident that a caller names as in [byRef]. An id is not looked up. */
    suspend fun idOf(ref: String): UUID

    suspend fun list(
        filter: IncidentFilter,
        cursor: String?,
        limit: Int,
    ): Page<Incident>
}
