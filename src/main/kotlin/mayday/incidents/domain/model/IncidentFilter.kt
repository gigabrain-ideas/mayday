package mayday.incidents.domain.model

import mayday.shared.domain.model.Severity
import java.time.Instant
import java.util.UUID

/** [query] is a literal part of the key, a space and the title ("INC-42 Checkout is down") in any case. Blank finds all. */
data class IncidentFilter(
    val statuses: Set<IncidentStatus> = emptySet(),
    val severities: Set<Severity> = emptySet(),
    val teamIds: Set<UUID> = emptySet(),
    val query: String? = null,
    val from: Instant? = null,
    val to: Instant? = null,
)
