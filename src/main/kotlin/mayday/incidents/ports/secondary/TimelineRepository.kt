package mayday.incidents.ports.secondary

import mayday.incidents.domain.model.TimelineEntry

interface TimelineRepository {
    suspend fun append(entry: TimelineEntry)
    suspend fun list(incidentId: String): List<TimelineEntry>
}
