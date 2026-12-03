package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.Shift

@Serializable
data class ShiftJson(
    val scheduleId: String,
    val userId: String? = null,
    val startsAt: Ts,
    val endsAt: Ts,
    val overrideId: String? = null,
)

fun Shift.toJson() = ShiftJson(scheduleId = scheduleId, userId = userId, startsAt = startsAt, endsAt = endsAt, overrideId = overrideId)
