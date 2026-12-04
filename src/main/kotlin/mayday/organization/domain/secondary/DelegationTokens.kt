package mayday.organization.domain.secondary

import mayday.organization.domain.model.Delegation
import mayday.organization.domain.model.TokenScope
import org.springframework.security.oauth2.jwt.Jwt

/** The identity provider exchanges the access token of the current call for a token with fewer [scopes] (RFC 8693). Null when the call has no access token. */
interface DelegationTokens {
    suspend fun exchange(scopes: Set<TokenScope>): Delegation?

    /** True when Mayday's own client issued [jwt] by token exchange: the token belongs to an agent run. */
    fun issued(jwt: Jwt): Boolean
}
