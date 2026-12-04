package mayday.incidents.domain.primary

import mayday.incidents.domain.model.Report
import mayday.incidents.domain.model.ReportQuery
import mayday.organization.domain.model.Principal

/** Incident and alert reports over a period. */
interface Reports {
    suspend fun report(q: ReportQuery): Report
}
