package mayday.identity.domain.secondary

import mayday.identity.domain.model.IdentityClaims

/** Reads the identity of the caller from the claims of a verified access token. */
fun interface TokenClaims {
    fun read(token: String, claims: Map<String, Any?>): IdentityClaims
}
