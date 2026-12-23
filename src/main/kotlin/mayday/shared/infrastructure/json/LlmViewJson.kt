package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.AuthStyle
import mayday.agents.domain.model.ClientAuth
import mayday.agents.domain.model.CredentialMode
import mayday.agents.domain.model.LlmView
import mayday.agents.domain.model.OAuthGrant

@Serializable
data class LlmViewJson(
    val provider: String,
    val model: String,
    val baseUrl: String,
    val effort: String,
    val enabled: Boolean,
    val hasApiKey: Boolean,
    val ready: Boolean,
    val authStyle: AuthStyle = AuthStyle.API_KEY,
    val credential: CredentialMode = CredentialMode.STATIC,
    val tokenUrl: String = "",
    val issuer: String = "",
    val grant: OAuthGrant = OAuthGrant.CLIENT_CREDENTIALS,
    val clientAuth: ClientAuth = ClientAuth.BASIC,
    val clientId: String = "",
    val hasClientSecret: Boolean = false,
    val assertionFile: String = "",
    val tokenFile: String = "",
    val scope: String = "",
    val tokenParams: Map<String, String> = emptyMap(),
    val headers: Map<String, String> = emptyMap(),
    val managedFields: List<String> = emptyList(),
    val pausedUntil: Ts? = null,
    val pauseReason: String = "",
    val efforts: List<String> = emptyList(),
    val defaultAuthStyles: Map<String, AuthStyle> = emptyMap(),
)

fun LlmView.toJson() =
    LlmViewJson(
        provider = provider,
        model = model,
        baseUrl = baseUrl,
        effort = effort,
        enabled = enabled,
        hasApiKey = hasApiKey,
        ready = ready,
        authStyle = authStyle,
        credential = credential,
        tokenUrl = tokenUrl,
        issuer = issuer,
        grant = grant,
        clientAuth = clientAuth,
        clientId = clientId,
        hasClientSecret = hasClientSecret,
        assertionFile = assertionFile,
        tokenFile = tokenFile,
        scope = scope,
        tokenParams = tokenParams,
        headers = headers,
        managedFields = managedFields,
        pausedUntil = pausedUntil,
        pauseReason = pauseReason,
        efforts = efforts,
        defaultAuthStyles = defaultAuthStyles,
    )
