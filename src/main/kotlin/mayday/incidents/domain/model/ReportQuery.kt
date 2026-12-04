package mayday.incidents.domain.model

import mayday.shared.domain.model.Severity
import java.time.Instant

data class ReportQuery(
    val teamIds: List<String> = emptyList(),
    val from: Instant,
    val to: Instant,
    val severities: List<Severity> = emptyList(),
)
