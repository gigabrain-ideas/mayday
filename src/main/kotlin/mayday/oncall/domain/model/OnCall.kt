package mayday.oncall.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

@Serializable
data class OnCall(
    val scheduleId: String,
    val scheduleName: String,
    val teamId: String,
    val userId: String? = null,
    val until: Ts? = null,
    val overrideId: String? = null,
)
