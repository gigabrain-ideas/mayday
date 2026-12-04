package mayday.identity.domain.secondary

import mayday.identity.domain.model.Delegation
import mayday.identity.domain.model.TokenScope

/** The identity provider exchanges the access token of the current call for a token with fewer [scopes] (RFC 8693). Null when the call has no access token. */
interface DelegationTokens {
    suspend fun exchange(scopes: Set<TokenScope>): Delegation?
}
