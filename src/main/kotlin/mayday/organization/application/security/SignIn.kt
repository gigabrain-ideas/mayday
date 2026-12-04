package mayday.organization.application.security

import kotlinx.coroutines.runBlocking
import mayday.organization.domain.model.serviceAccount
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.services.CallerToken
import mayday.shared.domain.model.Unauthenticated
import org.springframework.core.convert.converter.Converter
import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Component

/**
 * Signs in the caller of a verified access token. Spring Security calls it for HTTP on the virtual thread of the request;
 * the gRPC caller interceptor calls [of] for gRPC.
 */
@Component
class SignIn(
    private val identity: Identity,
) : Converter<Jwt, AbstractAuthenticationToken> {
    override fun convert(jwt: Jwt): AbstractAuthenticationToken =
        runBlocking {
            try {
                of(jwt)
            } catch (e: Unauthenticated) {
                throw BadCredentialsException(e.message, e)
            }
        }

    suspend fun of(jwt: Jwt): CallerToken {
        val principal = identity.signIn(jwt)
        val credential =
            when {
                principal.runId != null -> "delegated_token"
                jwt.serviceAccount -> "service_account"
                else -> "access_token"
            }
        return CallerToken(principal, credential, jwt)
    }
}
