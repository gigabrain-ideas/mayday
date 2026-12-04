package mayday.agents.domain.primary

import mayday.agents.domain.model.EffectiveLlm
import mayday.agents.domain.model.LlmPause
import java.time.Duration

/** The connection to the AI gateway, for the infrastructure that calls it. */
interface LlmConnection {
    /** The stored settings with the environment applied. */
    suspend fun effective(): EffectiveLlm

    /** Null when the provider is ready and no budget pause runs. Otherwise the reason. */
    suspend fun unavailable(): String?

    /** The gateway refused the call for budget. No call goes out before the end of the pause. */
    fun pause(
        retryAfter: Duration?,
        reason: String,
    ): LlmPause
}
