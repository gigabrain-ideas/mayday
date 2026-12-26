package mayday.incidents.domain.model

import mayday.shared.domain.model.Severity
import java.time.Instant
import java.util.UUID

data class ReportQuery(
    val teamIds: List<UUID> = emptyList(),
    /** Null is 30 days before the end. */
    val from: Instant? = null,
    /** Null is now. */
    val to: Instant? = null,
    val severities: List<Severity> = emptyList(),
)
