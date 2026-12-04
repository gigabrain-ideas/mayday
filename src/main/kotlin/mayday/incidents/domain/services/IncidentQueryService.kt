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

private val KEY = Regex("^([A-Za-z0-9]+)-(\\d+)$")

/** The incident of an id, a key (INC-42) or a number (42). */
internal suspend fun IncidentRepository.byRef(ref: String): Incident {
    KEY.matchEntire(ref)?.let { return byNumber(it.groupValues[2].toLong()) ?: throw NotFound("Incident") }
    ref.toLongOrNull()?.let { return byNumber(it) ?: throw NotFound("Incident") }
    return get(ref) ?: throw NotFound("Incident")
}

@Service
class IncidentQueryService(
    private val incidents: IncidentRepository,
    private val timeline: ActivityRepository,
) : IncidentQueries {
    @CanRead
    override suspend fun get(ref: String): Incident = incidents.byRef(ref)

    @CanRead
    override suspend fun list(
        filter: IncidentFilter,
        cursor: String?,
        limit: Int,
    ): Page<Incident> = incidents.list(filter, cursor, limit.coerceIn(1, 200))

    @CanRead
    override suspend fun timeline(ref: String): List<ActivityEntry> = timeline.list(Subject.incident(incidents.byRef(ref).id))
}
