package mayday.connections.domain.model

import mayday.connections.domain.model.AuthStyle
import mayday.connections.domain.model.ClientAuth
import mayday.connections.domain.model.CredentialMode
import mayday.connections.domain.model.OAuthGrant


data class LlmConfig(
    val provider: String = "anthropic",
    val model: String = "claude-opus-5-5",
    val apiKeySealed: String = "",
    val baseUrl: String = "",
    val effort: String = "high",
    val enabled: Boolean = false,
    /** Null: the provider default (anthropic = API_KEY, openai = BEARER). */
    val authStyle: AuthStyle? = null,
    val credential: CredentialMode = CredentialMode.STATIC,
    val tokenUrl: String = "",
    val issuer: String = "",
    val grant: OAuthGrant = OAuthGrant.CLIENT_CREDENTIALS,
    val clientAuth: ClientAuth = ClientAuth.BASIC,
    val clientId: String = "",
    val clientSecretSealed: String = "",
    val assertionFile: String = "",
    val tokenFile: String = "",
    val scope: String = "",
    val tokenParams: Map<String, String> = emptyMap(),
    val headers: Map<String, String> = emptyMap(),
) {
    val api: LlmApi get() = LlmApi.of(provider)
    val effectiveAuthStyle: AuthStyle get() = authStyle ?: if (api == LlmApi.OPENAI) AuthStyle.BEARER else AuthStyle.API_KEY
}
