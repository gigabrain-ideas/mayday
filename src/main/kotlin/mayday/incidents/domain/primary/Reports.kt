package mayday.incidents.domain.primary

import mayday.organization.domain.model.Principal
import mayday.incidents.domain.model.Report
import mayday.incidents.domain.model.ReportQuery

/** Incident and alert reports over a period. */
interface Reports {
    suspend fun report(q: ReportQuery): Report
}
