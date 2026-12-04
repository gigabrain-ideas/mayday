package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.OnCall

@Serializable
data class OnCallJson(
    val scheduleId: String,
    val scheduleName: String,
    val teamIds: List<String> = emptyList(),
    val userId: String? = null,
    val until: Ts? = null,
    val overrideId: String? = null,
)

fun OnCall.toJson() =
    OnCallJson(
        scheduleId = scheduleId,
        scheduleName = scheduleName,
        teamIds = teamIds,
        userId = userId,
        until = until,
        overrideId = overrideId,
    )
