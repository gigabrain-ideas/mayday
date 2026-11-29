package mayday.agents.domain.model

import kotlinx.serialization.Serializable

/** [active]: the agent works on the run, so its delegated token is valid and the reaper watches it. */
@Serializable
enum class RunStatus(val terminal: Boolean, val active: Boolean) {
    QUEUED(false, true), DISPATCHED(false, true), RUNNING(false, true),
    AWAITING_APPROVAL(false, false),
    SUCCEEDED(true, false), FAILED(true, false), CANCELLED(true, false), REJECTED(true, false),
}
