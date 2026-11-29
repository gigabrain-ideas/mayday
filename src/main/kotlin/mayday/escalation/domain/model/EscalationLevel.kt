package mayday.escalation.domain.model

import kotlinx.serialization.Serializable

/** The [targets] are paged together. The next level is paged after [delayMinutes] without acknowledgement. */
@Serializable
data class EscalationLevel(val delayMinutes: Int, val targets: List<EscalationTarget>)
