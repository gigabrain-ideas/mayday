package mayday.oncall.domain.model

import java.time.Instant

data class OnCall(
    val scheduleId: String,
    val scheduleName: String,
    val teamIds: List<String>,
    val userId: String? = null,
    val until: Instant? = null,
    val overrideId: String? = null,
)
