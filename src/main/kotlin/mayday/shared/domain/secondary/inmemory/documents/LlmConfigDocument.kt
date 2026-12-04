package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.AuthStyle
import mayday.agents.domain.model.ClientAuth
import mayday.agents.domain.model.CredentialMode
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.OAuthGrant

@Serializable
data class LlmConfigDocument(
    val provider: String = "anthropic",
    val model: String = "claude-opus-5-5",
    val apiKeySealed: String = "",
    val baseUrl: String = "",
    val effort: String = "high",
    val enabled: Boolean = false,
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
)

fun LlmConfig.toDocument() =
    LlmConfigDocument(
        provider = provider,
        model = model,
        apiKeySealed = apiKeySealed,
        baseUrl = baseUrl,
        effort = effort,
        enabled = enabled,
        authStyle = authStyle,
        credential = credential,
        tokenUrl = tokenUrl,
        issuer = issuer,
        grant = grant,
        clientAuth = clientAuth,
        clientId = clientId,
        clientSecretSealed = clientSecretSealed,
        assertionFile = assertionFile,
        tokenFile = tokenFile,
        scope = scope,
        tokenParams = tokenParams,
        headers = headers,
    )

fun LlmConfigDocument.toDomain() =
    LlmConfig(
        provider = provider,
        model = model,
        apiKeySealed = apiKeySealed,
        baseUrl = baseUrl,
        effort = effort,
        enabled = enabled,
        authStyle = authStyle,
        credential = credential,
        tokenUrl = tokenUrl,
        issuer = issuer,
        grant = grant,
        clientAuth = clientAuth,
        clientId = clientId,
        clientSecretSealed = clientSecretSealed,
        assertionFile = assertionFile,
        tokenFile = tokenFile,
        scope = scope,
        tokenParams = tokenParams,
        headers = headers,
    )
