package mayday.agents.domain.model

/** The stored LLM settings with the environment applied, and the plain secrets. */
data class EffectiveLlm(val config: LlmConfig, val apiKey: String, val clientSecret: String, val managed: List<String>)
