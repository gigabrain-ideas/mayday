package mayday.oncall.domain.model

import mayday.shared.domain.model.Severity
import java.time.Instant
import java.util.UUID

/** An alert that started to fire at [firingSince] and has no escalation from then on. */
data class UnpagedAlert(
    val id: UUID,
    val severity: Severity,
    val teamIds: List<UUID>,
    val firingSince: Instant,
)
