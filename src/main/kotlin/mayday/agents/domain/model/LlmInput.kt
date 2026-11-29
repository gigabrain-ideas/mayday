package mayday.agents.domain.model

import kotlinx.serialization.Serializable

/** Null keeps the stored value. An empty secret removes it. */
@Serializable
data class LlmInput(
    val provider: String? = null,
    val model: String? = null,
    val apiKey: String? = null,
    val baseUrl: String? = null,
    val effort: String? = null,
    val enabled: Boolean? = null,
    val authStyle: AuthStyle? = null,
    val credential: CredentialMode? = null,
    val tokenUrl: String? = null,
    val issuer: String? = null,
    val grant: OAuthGrant? = null,
    val clientAuth: ClientAuth? = null,
    val clientId: String? = null,
    val clientSecret: String? = null,
    val assertionFile: String? = null,
    val tokenFile: String? = null,
    val scope: String? = null,
    val tokenParams: Map<String, String>? = null,
    val headers: Map<String, String>? = null,
)
