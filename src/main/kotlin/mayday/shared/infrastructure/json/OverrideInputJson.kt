package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.OverrideInput

@Serializable
data class OverrideInputJson(
    val scheduleId: String,
    val userId: String,
    val startsAt: Ts,
    val endsAt: Ts,
    val reason: String = "",
)

fun OverrideInput.toJson() =
    OverrideInputJson(
        scheduleId = scheduleId,
        userId = userId,
        startsAt = startsAt,
        endsAt = endsAt,
        reason = reason,
    )

fun OverrideInputJson.toDomain() =
    OverrideInput(
        scheduleId = scheduleId,
        userId = userId,
        startsAt = startsAt,
        endsAt = endsAt,
        reason = reason,
    )
