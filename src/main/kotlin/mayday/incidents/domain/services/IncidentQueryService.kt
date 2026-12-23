package mayday.incidents.domain.services

import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.organization.domain.services.CanRead
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.IncidentKey
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Page
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class IncidentQueryService(
    private val incidents: IncidentRepository,
) : IncidentQueries {
    @CanRead
    override suspend fun get(id: UUID): Incident = incidents.get(id) ?: throw NotFound("Incident")

    @CanRead
    override suspend fun byRef(ref: String): Incident = numbered(ref) ?: get(id(ref))

    @CanRead
    override suspend fun idOf(ref: String): UUID = numbered(ref)?.id ?: id(ref)

    /** Null when [ref] is neither a key nor a number. */
    private suspend fun numbered(ref: String): Incident? {
        val number = IncidentKey.parse(ref)?.number ?: ref.toLongOrNull() ?: return null
        return incidents.byNumber(number) ?: throw NotFound("Incident")
    }

    private fun id(ref: String) = Ids.of(ref, "incident reference")

    @CanRead
    override suspend fun list(
        filter: IncidentFilter,
        cursor: String?,
        limit: Int,
    ): Page<Incident> = incidents.list(filter, cursor, limit.coerceIn(1, 200))
}
