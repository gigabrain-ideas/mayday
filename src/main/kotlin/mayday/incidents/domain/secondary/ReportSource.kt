package mayday.incidents.domain.secondary

import mayday.alerting.domain.model.AlertFilter
import mayday.incidents.domain.model.AlertCount
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter

/** The rows that reports read. A storage adapter may serve them from a pool of its own, so reports cannot starve other work. */
interface ReportSource {
    /** All incidents reported in [IncidentFilter.from, IncidentFilter.to) that match the filter. */
    suspend fun incidents(
        filter: IncidentFilter,
        consumer: (Incident) -> Unit,
    )

    /** One row per team and UTC day with alerts. */
    suspend fun alertCounts(filter: AlertFilter): List<AlertCount>
}
