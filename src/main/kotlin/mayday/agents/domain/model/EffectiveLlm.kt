package mayday.agents.domain.model

/** The stored LLM settings with the environment applied, and the plain secrets. */
data class EffectiveLlm(
    val config: LlmConfig,
    val apiKey: String,
    val clientSecret: String,
    val managed: List<String>,
) {
    val spec: CredentialSpec
        get() =
            CredentialSpec(
                mode = config.credential,
                staticSecret = apiKey,
                tokenUrl = config.tokenUrl,
                issuer = config.issuer,
                grant = config.grant,
                clientAuth = config.clientAuth,
                clientId = config.clientId,
                clientSecret = clientSecret,
                assertionFile = config.assertionFile,
                tokenFile = config.tokenFile,
                scope = config.scope,
                tokenParams = config.tokenParams,
            )

    /** The provider is enabled and has a complete credential. */
    val ready: Boolean get() = config.enabled && spec.complete
}
