package mayday.incidents.domain.primary

import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.Subject
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.shared.domain.model.Page
import java.util.UUID

/** Reads of incidents and their timelines. They carry no domain rule, so they go straight to storage. */
interface IncidentQueries {
    suspend fun get(id: UUID): Incident

    /** The incident of a number, as its key shows it: 42 for INC-42. */
    suspend fun byNumber(number: Long): Incident

    suspend fun list(
        filter: IncidentFilter,
        cursor: String?,
        limit: Int,
    ): Page<Incident>

    suspend fun timeline(id: UUID): List<ActivityEntry>
}
