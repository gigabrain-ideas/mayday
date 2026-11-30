package mayday.infrastructure.llm

import mayday.infrastructure.credentials.AuthStyle
import mayday.infrastructure.credentials.ClientAuth
import mayday.infrastructure.credentials.CredentialMode
import mayday.infrastructure.credentials.OAuthGrant

import java.time.Instant

data class LlmView(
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
    /** Fields that the environment sets. The UI shows them read-only. */
    val managedFields: List<String> = emptyList(),
    /** Set after the gateway answered HTTP 429. Mayday makes no LLM call before this time. */
    val pausedUntil: Instant? = null,
    val pauseReason: String = "",
)
