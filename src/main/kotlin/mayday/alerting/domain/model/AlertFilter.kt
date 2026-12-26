package mayday.alerting.domain.model

import mayday.shared.domain.model.Severity
import java.time.Instant
import java.util.UUID

/** [query] is a literal part of the title in any case. Blank finds all. */
data class AlertFilter(
    val statuses: Set<AlertStatus> = emptySet(),
    val severities: Set<Severity> = emptySet(),
    val teamIds: Set<UUID> = emptySet(),
    val query: String? = null,
    val from: Instant? = null,
    val to: Instant? = null,
)
