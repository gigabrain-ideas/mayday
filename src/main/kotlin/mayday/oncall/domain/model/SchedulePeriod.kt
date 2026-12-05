package mayday.oncall.domain.model

import java.time.Instant
import java.util.UUID

/** One continuous period with one person on call, resolved from the rotations and overrides. [userId] is null when nobody is on call. */
data class SchedulePeriod(
    val scheduleId: UUID,
    val userId: UUID? = null,
    val startsAt: Instant,
    val endsAt: Instant,
    val overrideId: UUID? = null,
    /** The position of the rotation that put [userId] on call. Null for an override or nobody. */
    val rotation: Int? = null,
)
