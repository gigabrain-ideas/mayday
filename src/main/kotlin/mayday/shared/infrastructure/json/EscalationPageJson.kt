package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.escalation.domain.model.EscalationPage

@Serializable
data class EscalationPageJson(
    val at: Ts,
    val level: Int,
    val cycle: Int,
    val userIds: List<String> = emptyList(),
    val manual: Boolean = false,
    val failed: Boolean = false,
)

fun EscalationPage.toJson() = EscalationPageJson(at = at, level = level, cycle = cycle, userIds = userIds, manual = manual, failed = failed)
