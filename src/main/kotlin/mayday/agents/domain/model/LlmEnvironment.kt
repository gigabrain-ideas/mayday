package mayday.agents.domain.model

import mayday.agents.domain.model.AuthStyle
import mayday.agents.domain.model.ClientAuth
import mayday.agents.domain.model.CredentialMode
import mayday.agents.domain.model.OAuthGrant

/** Environment settings of the internal agent. A non-null value overrides the stored setting and locks it in the UI. */
data class LlmEnvironment(
    val provider: String? = null,
    val model: String? = null,
    val baseUrl: String? = null,
    val effort: String? = null,
    val enabled: Boolean? = null,
    val apiKey: String? = null,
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
    /** Names of the fields that the environment sets (LlmView JSON names). */
    val managedFields: List<String>
        get() =
            buildList {
                if (provider != null) add("provider")
                if (model != null) add("model")
                if (baseUrl != null) add("baseUrl")
                if (effort != null) add("effort")
                if (enabled != null) add("enabled")
                if (apiKey != null) add("apiKey")
                if (authStyle != null) add("authStyle")
                if (credential != null) add("credential")
                if (tokenUrl != null) add("tokenUrl")
                if (issuer != null) add("issuer")
                if (grant != null) add("grant")
                if (clientAuth != null) add("clientAuth")
                if (clientId != null) add("clientId")
                if (clientSecret != null) add("clientSecret")
                if (assertionFile != null) add("assertionFile")
                if (tokenFile != null) add("tokenFile")
                if (scope != null) add("scope")
                if (tokenParams != null) add("tokenParams")
                if (headers != null) add("headers")
            }
}
