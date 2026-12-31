package mayday.alerting.domain.primary

import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertFilter
import mayday.shared.domain.model.Page
import java.util.UUID

/** The cache of the first list pages. A context that changes what an alert list shows evicts it. */
const val ALERT_PAGES_CACHE = "alert-pages"

/** Reads of alerts. They carry no domain rule, so they go straight to storage. */
interface AlertQueries {
    suspend fun get(id: UUID): Alert

    suspend fun list(
        filter: AlertFilter,
        cursor: String?,
        limit: Int,
    ): Page<Alert>

    suspend fun count(filter: AlertFilter): Long
}
