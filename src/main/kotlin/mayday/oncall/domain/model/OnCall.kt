package mayday.oncall.domain.model

import java.time.Instant
import java.util.UUID

data class OnCall(
    val scheduleId: UUID,
    val scheduleName: String,
    val teamIds: List<UUID>,
    val userId: UUID? = null,
    val until: Instant? = null,
    val overrideId: UUID? = null,
)
