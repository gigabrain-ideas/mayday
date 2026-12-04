package mayday.agents.domain.model

/** Form fields that Mayday sets itself. Extra token parameters cannot replace them. */
val RESERVED_TOKEN_PARAMS =
    setOf(
        "grant_type",
        "client_id",
        "client_secret",
        "client_assertion",
        "client_assertion_type",
        "subject_token",
        "scope",
    )

/** Plain (unsealed) credential settings. Equal specs share one cached token. */
data class CredentialSpec(
    val mode: CredentialMode,
    val staticSecret: String = "",
    val tokenUrl: String = "",
    /** OIDC issuer. Without [tokenUrl], Mayday reads the token endpoint from the issuer metadata (OIDC Discovery, RFC 8414). */
    val issuer: String = "",
    val grant: OAuthGrant = OAuthGrant.CLIENT_CREDENTIALS,
    val clientAuth: ClientAuth = ClientAuth.BASIC,
    val clientId: String = "",
    val clientSecret: String = "",
    val assertionFile: String = "",
    val tokenFile: String = "",
    val scope: String = "",
    /** Extra form fields of the token request, for example `audience` or `resource` (RFC 8707). */
    val tokenParams: Map<String, String> = emptyMap(),
) {
    /** True when the settings are enough to get a token. */
    val complete: Boolean
        get() =
            when (mode) {
                CredentialMode.NONE -> {
                    true
                }

                CredentialMode.STATIC -> {
                    staticSecret.isNotEmpty()
                }

                CredentialMode.FILE -> {
                    tokenFile.isNotEmpty()
                }

                CredentialMode.OAUTH2 -> {
                    (tokenUrl.isNotEmpty() || issuer.isNotEmpty()) &&
                        when (grant) {
                            OAuthGrant.CLIENT_CREDENTIALS -> {
                                clientId.isNotEmpty() &&
                                    (clientSecret.isNotEmpty() || assertionFile.isNotEmpty())
                            }

                            OAuthGrant.TOKEN_EXCHANGE -> {
                                assertionFile.isNotEmpty()
                            }
                        }
                }
            }

    override fun toString() =
        "CredentialSpec(mode=$mode, grant=$grant, tokenUrl=$tokenUrl, issuer=$issuer, clientId=$clientId, scope=$scope, tokenParams=${tokenParams.keys})"
}
