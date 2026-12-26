package mayday.agents.domain.primary

import mayday.agents.domain.model.EffectiveLlm

/** The connection to the AI gateway, for the infrastructure that calls it. */
fun interface LlmConnection {
    /** The stored settings with the environment applied. */
    suspend fun effective(): EffectiveLlm
}
