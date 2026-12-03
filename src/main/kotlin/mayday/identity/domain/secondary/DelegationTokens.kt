package mayday.identity.domain.secondary

import mayday.identity.domain.model.Credential
import mayday.identity.domain.model.Delegation
import mayday.identity.domain.model.TokenScope

/** The identity provider exchanges the credential of a person for a token with fewer [scopes] (RFC 8693). */
interface DelegationTokens {
    suspend fun exchange(subject: Credential, scopes: Set<TokenScope>): Delegation
}
