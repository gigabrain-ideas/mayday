package mayday.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.infrastructure.credentials.AuthStyle
import mayday.infrastructure.credentials.ClientAuth
import mayday.infrastructure.credentials.CredentialMode
import mayday.infrastructure.llm.LlmInput
import mayday.infrastructure.credentials.OAuthGrant

@Serializable
data class LlmInputJson(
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

fun LlmInput.toJson() = LlmInputJson(
    provider = provider, model = model, apiKey = apiKey, baseUrl = baseUrl, effort = effort, enabled = enabled,
    authStyle = authStyle, credential = credential, tokenUrl = tokenUrl, issuer = issuer, grant = grant, clientAuth = clientAuth,
    clientId = clientId, clientSecret = clientSecret, assertionFile = assertionFile, tokenFile = tokenFile, scope = scope,
    tokenParams = tokenParams, headers = headers,
)

fun LlmInputJson.toDomain() = LlmInput(
    provider = provider, model = model, apiKey = apiKey, baseUrl = baseUrl, effort = effort, enabled = enabled,
    authStyle = authStyle, credential = credential, tokenUrl = tokenUrl, issuer = issuer, grant = grant, clientAuth = clientAuth,
    clientId = clientId, clientSecret = clientSecret, assertionFile = assertionFile, tokenFile = tokenFile, scope = scope,
    tokenParams = tokenParams, headers = headers,
)
