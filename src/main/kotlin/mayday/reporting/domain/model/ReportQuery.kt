package mayday.reporting.domain.model

import java.time.Instant
import mayday.shared.domain.model.Severity

data class ReportQuery(
    val teamIds: List<String> = emptyList(),
    val from: Instant,
    val to: Instant,
    val severities: List<Severity> = emptyList(),
)
