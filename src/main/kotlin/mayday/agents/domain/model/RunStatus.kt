package mayday.agents.domain.model

/** [active]: the agent works on the run, so its delegated token is valid and the reaper watches it. */
enum class RunStatus(
    val terminal: Boolean,
    val active: Boolean,
) {
    QUEUED(false, true),
    DISPATCHED(false, true),
    RUNNING(false, true),
    AWAITING_APPROVAL(false, false),
    SUCCEEDED(true, false),
    FAILED(true, false),
    CANCELLED(true, false),
    REJECTED(true, false),
    ;

    /** A run never leaves a terminal status, and never goes back to the queue or from RUNNING to DISPATCHED. */
    fun canBecome(next: RunStatus): Boolean =
        when (this) {
            QUEUED -> next != QUEUED && next != REJECTED
            DISPATCHED, RUNNING -> next in setOf(RUNNING, AWAITING_APPROVAL, SUCCEEDED, FAILED, CANCELLED)
            AWAITING_APPROVAL -> next in setOf(SUCCEEDED, REJECTED, CANCELLED)
            SUCCEEDED, FAILED, CANCELLED, REJECTED -> false
        }
}
