package mayday.incidents.domain.secondary

import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.shared.domain.model.Page
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable
import java.util.UUID

const val INCIDENT_PAGES_CACHE = "incident-pages"

/** The first page of each incident list, which every open tab reloads, is in [INCIDENT_PAGES_CACHE]. A save here evicts it. */
interface IncidentRepository {
    /** Allocate the next monotonic incident number. Never reuses a number. */
    suspend fun nextNumber(): Long

    suspend fun get(id: UUID): Incident?

    suspend fun byNumber(number: Long): Incident?

    /** Optimistic concurrency: fails with Conflict when the stored version differs from [expectedVersion]. */
    @CacheEvict(INCIDENT_PAGES_CACHE, allEntries = true)
    suspend fun save(
        incident: Incident,
        expectedVersion: Long?,
    )

    /** Newest first. Cursor is opaque to callers. */
    @Cacheable(INCIDENT_PAGES_CACHE, key = "{#filter, #limit}", condition = "#cursor == null", sync = true)
    suspend fun list(
        filter: IncidentFilter,
        cursor: String?,
        limit: Int,
    ): Page<Incident>
}
