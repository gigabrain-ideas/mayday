package mayday.identity.ports.secondary

import mayday.identity.domain.model.DelegationClaims

interface DelegationTokens {
    fun sign(claims: DelegationClaims): String

    /** The claims of a delegation token with a valid signature, else null. Expiry is for the caller to check. */
    fun read(token: String): DelegationClaims?
}
