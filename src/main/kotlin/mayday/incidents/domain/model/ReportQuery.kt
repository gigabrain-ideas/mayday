package mayday.incidents.domain.model

import mayday.shared.domain.model.Severity
import java.time.Instant
import java.util.UUID

data class ReportQuery(
    val teamIds: List<UUID> = emptyList(),
    val from: Instant,
    val to: Instant,
    val severities: List<Severity> = emptyList(),
)
