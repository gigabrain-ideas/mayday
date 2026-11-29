package mayday.oncall.domain.model

import java.time.Instant

/** One continuous period with one person on call. [userId] is null when nobody is on call. */
data class Shift(
    val scheduleId: String,
    val userId: String? = null,
    val startsAt: Instant,
    val endsAt: Instant,
    val overrideId: String? = null,
)
