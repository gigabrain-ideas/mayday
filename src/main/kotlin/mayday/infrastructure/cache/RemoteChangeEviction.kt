package mayday.infrastructure.cache

import mayday.alerting.ports.secondary.ALERT_PAGES_CACHE
import mayday.incidents.ports.secondary.INCIDENT_PAGES_CACHE
import mayday.shared.ports.secondary.EventBus
import org.springframework.cache.CacheManager
import org.springframework.stereotype.Component

/** Clears the cached list pages when an alert or incident changes on another replica. A save on this replica evicts them itself. */
@Component
class RemoteChangeEviction(events: EventBus, caches: CacheManager) {
    init {
        val alertPages = checkNotNull(caches.getCache(ALERT_PAGES_CACHE))
        val incidentPages = checkNotNull(caches.getCache(INCIDENT_PAGES_CACHE))
        events.subscribe { e ->
            val resync = e.type == EventBus.RESYNC
            if (resync || (e.type.startsWith("alert.") && e.type !in ALERT_ROW_UNCHANGED)) alertPages.invalidate()
            if (resync || e.type.startsWith("incident.")) incidentPages.invalidate()
        }
    }

    private companion object {
        /** Paging changes no alert row, so it keeps the pages. */
        val ALERT_ROW_UNCHANGED = setOf("alert.paged", "alert.page_failed", "alert.escalation_exhausted")
    }
}
