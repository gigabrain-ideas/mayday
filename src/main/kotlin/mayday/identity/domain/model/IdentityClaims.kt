package mayday.identity.domain.model

/**
 * What the identity provider says about the caller of a request. The adapter reads it from a verified access token.
 *
 * [externalId] is `<issuer>|<sub>`. [groups] is null when the groups are unknown (group sync off, or group overage).
 * [client] is the OAuth client that the token was issued to. [serviceAccount] is true for a client credentials token.
 * [delegationId] is set for a token that Mayday exchanged for an agent run.
 * [integrationClient] is the client of an integration token: client credentials with only the alert scope.
 */
data class IdentityClaims(
    val externalId: String,
    val email: String?,
    val emailVerified: Boolean,
    val name: String?,
    val groups: Set<String>?,
    val scopes: Set<TokenScope>,
    val client: String?,
    val serviceAccount: Boolean,
    val delegationId: String?,
    val credential: Credential?,
) {
    val integrationClient: String? get() = client?.takeIf { serviceAccount && scopes == Principal.INTEGRATION }
}
