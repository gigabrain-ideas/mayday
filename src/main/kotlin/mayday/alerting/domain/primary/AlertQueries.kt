package mayday.alerting.domain.primary

import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertFilter
import mayday.shared.domain.model.Page

/** Reads of alerts. They carry no domain rule, so they go straight to storage. */
interface AlertQueries {
    suspend fun get(id: String): Alert

    suspend fun list(
        filter: AlertFilter,
        cursor: String?,
        limit: Int,
    ): Page<Alert>

    suspend fun count(filter: AlertFilter): Long
}
