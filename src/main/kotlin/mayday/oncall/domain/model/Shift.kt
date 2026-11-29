package mayday.oncall.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

/** One continuous period with one person on call. [userId] is null when nobody is on call. */
@Serializable
data class Shift(
    val scheduleId: String,
    val userId: String? = null,
    val startsAt: Ts,
    val endsAt: Ts,
    val overrideId: String? = null,
)
