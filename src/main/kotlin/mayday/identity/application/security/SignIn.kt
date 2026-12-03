package mayday.identity.application.security

import kotlinx.coroutines.runBlocking
import mayday.identity.domain.model.Principal
import mayday.identity.domain.primary.Identity
import mayday.identity.domain.secondary.TokenClaims
import mayday.identity.domain.services.audit
import mayday.shared.domain.model.Unauthenticated
import org.springframework.core.convert.converter.Converter
import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Component

/** A caller that Spring Security authenticated: the verified token and the principal that identity signed in. */
class CallerAuthentication(private val caller: Principal, private val token: Jwt, val credential: String) :
    AbstractAuthenticationToken(emptyList<GrantedAuthority>()) {
    init { isAuthenticated = true }

    override fun getPrincipal(): Principal = caller
    override fun getCredentials(): Jwt = token
    fun audit() = caller.audit(credential)
}

/**
 * Signs in the caller of a verified Keycloak token. Spring Security calls it for HTTP on the virtual thread of the request;
 * the gRPC caller interceptor calls [of] for gRPC.
 */
@Component
class SignIn(private val identity: Identity, private val claims: TokenClaims) : Converter<Jwt, AbstractAuthenticationToken> {
    override fun convert(jwt: Jwt): AbstractAuthenticationToken = runBlocking {
        try {
            of(jwt)
        } catch (e: Unauthenticated) {
            throw BadCredentialsException(e.message, e)
        }
    }

    suspend fun of(jwt: Jwt): CallerAuthentication {
        val c = claims.read(jwt.tokenValue, jwt.claims)
        val credential = when {
            c.delegationId != null -> "delegated_token"
            c.serviceAccount -> "service_account"
            else -> "access_token"
        }
        return CallerAuthentication(identity.signIn(c), jwt, credential)
    }
}
