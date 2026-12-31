package mayday.alerting.domain.secondary

import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertPosition
import mayday.alerting.domain.primary.ALERT_PAGES_CACHE
import mayday.shared.domain.model.Page
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable
import java.util.UUID

/** The first page of each alert list, which every open tab reloads, is in [ALERT_PAGES_CACHE]. A save here evicts it. */
interface AlertRepository {
    suspend fun get(id: UUID): Alert?

    /** The latest alert of exactly the teams [teamIds] with [fingerprint]. A fingerprint is unique only within one set of teams. */
    suspend fun latestByFingerprint(
        teamIds: List<UUID>,
        fingerprint: String,
    ): Alert?

    @CacheEvict(ALERT_PAGES_CACHE, allEntries = true)
    suspend fun save(
        alert: Alert,
        expectedVersion: Long?,
    )

    /** In [AlertPosition] order, newest first. A [cursor] that is not a position fails with Invalid. */
    @Cacheable(ALERT_PAGES_CACHE, key = "{#filter, #limit}", condition = "#cursor == null", sync = true)
    suspend fun list(
        filter: AlertFilter,
        cursor: String?,
        limit: Int,
    ): Page<Alert>

    suspend fun count(filter: AlertFilter): Long
}
