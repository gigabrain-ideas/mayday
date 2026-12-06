package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.OnCall

@Serializable
data class OnCallJson(
    val scheduleId: Id,
    val scheduleName: String,
    val teamIds: List<Id> = emptyList(),
    val userId: OptionalId = null,
    val until: Ts? = null,
    val overrideId: OptionalId = null,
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
