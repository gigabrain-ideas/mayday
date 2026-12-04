package mayday.reporting.domain.primary

import mayday.organization.domain.model.Principal
import mayday.reporting.domain.model.Report
import mayday.reporting.domain.model.ReportQuery

/** Incident and alert reports over a period. */
interface Reports {
    suspend fun report(q: ReportQuery): Report
}
