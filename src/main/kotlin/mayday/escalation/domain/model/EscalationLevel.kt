package mayday.escalation.domain.model


/** The [targets] are paged together. The next level is paged after [delayMinutes] without acknowledgement. */
data class EscalationLevel(val delayMinutes: Int, val targets: List<EscalationTarget>)
