package mayday.oncall.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

@Serializable
data class OverrideInput(
    val scheduleId: String,
    val userId: String,
    val startsAt: Ts,
    val endsAt: Ts,
    val reason: String = "",
)
