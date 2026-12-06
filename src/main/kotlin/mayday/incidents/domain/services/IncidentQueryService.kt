package mayday.incidents.domain.services

import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.Subject
import mayday.history.domain.secondary.ActivityRepository
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.organization.domain.services.CanRead
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Page
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class IncidentQueryService(
    private val incidents: IncidentRepository,
    private val timeline: ActivityRepository,
) : IncidentQueries {
    @CanRead
    override suspend fun get(id: UUID): Incident = incidents.get(id) ?: throw NotFound("Incident")

    @CanRead
    override suspend fun byNumber(number: Long): Incident = incidents.byNumber(number) ?: throw NotFound("Incident")

    @CanRead
    override suspend fun list(
        filter: IncidentFilter,
        cursor: String?,
        limit: Int,
    ): Page<Incident> = incidents.list(filter, cursor, limit.coerceIn(1, 200))

    @CanRead
    override suspend fun timeline(id: UUID): List<ActivityEntry> = timeline.list(Subject.incident(get(id).id))
}
