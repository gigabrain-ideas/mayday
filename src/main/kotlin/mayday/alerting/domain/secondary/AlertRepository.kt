package mayday.alerting.domain.secondary

import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable
import mayday.shared.domain.model.Page
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertFilter

const val ALERT_PAGES_CACHE = "alert-pages"

/** The first page of each alert list, which every open tab reloads, is in [ALERT_PAGES_CACHE]. A save here evicts it. */
interface AlertRepository {
    suspend fun get(id: String): Alert?
    /** The latest alert of [teamId] with [fingerprint]. A fingerprint is unique only within a team. */
    suspend fun latestByFingerprint(teamId: String, fingerprint: String): Alert?
    @CacheEvict(ALERT_PAGES_CACHE, allEntries = true)
    suspend fun save(alert: Alert, expectedVersion: Long?)

    @Cacheable(ALERT_PAGES_CACHE, key = "{#filter, #limit}", condition = "#cursor == null", sync = true)
    suspend fun list(filter: AlertFilter, cursor: String?, limit: Int): Page<Alert>
    suspend fun count(filter: AlertFilter): Long
}
