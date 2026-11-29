package mayday.escalation.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

/** [level] is 1-based. [userIds] is empty when the level reached nobody. */
@Serializable
data class EscalationPage(val at: Ts, val level: Int, val cycle: Int, val userIds: List<String> = emptyList(), val manual: Boolean = false, val failed: Boolean = false)
