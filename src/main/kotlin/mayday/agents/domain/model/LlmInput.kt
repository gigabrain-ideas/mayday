package mayday.agents.domain.model

import mayday.agents.domain.model.AuthStyle
import mayday.agents.domain.model.ClientAuth
import mayday.agents.domain.model.CredentialMode
import mayday.agents.domain.model.OAuthGrant

/** Null keeps the stored value. An empty secret removes it. */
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
) {
    /** Names of the fields that the input changes. */
    val changedFields: List<String>
        get() =
            listOfNotNull(
                "provider".takeIf { provider != null },
                "model".takeIf { model != null },
                "apiKey".takeIf { apiKey != null },
                "baseUrl".takeIf { baseUrl != null },
                "effort".takeIf { effort != null },
                "enabled".takeIf { enabled != null },
                "authStyle".takeIf { authStyle != null },
                "credential".takeIf { credential != null },
                "tokenUrl".takeIf { tokenUrl != null },
                "issuer".takeIf { issuer != null },
                "grant".takeIf { grant != null },
                "clientAuth".takeIf { clientAuth != null },
                "clientId".takeIf { clientId != null },
                "clientSecret".takeIf { clientSecret != null },
                "assertionFile".takeIf { assertionFile != null },
                "tokenFile".takeIf { tokenFile != null },
                "scope".takeIf { scope != null },
                "tokenParams".takeIf { tokenParams != null },
                "headers".takeIf { headers != null },
            ).sorted()
}
