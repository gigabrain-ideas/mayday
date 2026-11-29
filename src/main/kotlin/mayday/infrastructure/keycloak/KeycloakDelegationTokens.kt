package mayday.infrastructure.keycloak

import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.coroutines.reactor.awaitSingleOrNull
import mayday.identity.domain.model.Credential
import mayday.identity.domain.model.Delegation
import mayday.identity.domain.model.TokenScope
import mayday.identity.ports.secondary.DelegationTokens
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Unavailable
import org.springframework.beans.factory.ObjectProvider
import org.springframework.security.oauth2.client.endpoint.TokenExchangeGrantRequest
import org.springframework.security.oauth2.client.endpoint.WebClientReactiveTokenExchangeTokenResponseClient
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.OAuth2AuthorizationException
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder
import org.springframework.stereotype.Component

/**
 * Standard token exchange (RFC 8693) at Keycloak with Mayday's client registration `keycloak`
 * (`spring.security.oauth2.client.registration.keycloak.*`, grant type `urn:ietf:params:oauth:grant-type:token-exchange`).
 * The token id (`jti`) binds the delegation to its run.
 */
@Component
class KeycloakDelegationTokens(
    private val registrations: ObjectProvider<ReactiveClientRegistrationRepository>,
    private val decoder: ObjectProvider<ReactiveJwtDecoder>,
) : DelegationTokens {
    private val client = WebClientReactiveTokenExchangeTokenResponseClient()

    override suspend fun exchange(subject: Credential, scopes: Set<TokenScope>): Delegation {
        val registration = registrations.ifAvailable?.findByRegistrationId(REGISTRATION)?.awaitSingleOrNull()
            ?: throw Unavailable("Token exchange is not configured. Set the client registration '$REGISTRATION'.")
        val request = TokenExchangeGrantRequest(
            ClientRegistration.withClientRegistration(registration).scope(KeycloakScopes.names(scopes)).build(),
            OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, subject.token, null, null),
            null,
        )
        val token = try {
            client.getTokenResponse(request).awaitSingle().accessToken
        } catch (e: OAuth2AuthorizationException) {
            throw Forbidden("The identity provider refused the delegation: ${e.error.errorCode}")
        }
        val jwt = decoder.getObject().decode(token.tokenValue).awaitSingle()
        return Delegation(jwt.id ?: throw Unavailable("The identity provider issued a token without an id"), token.tokenValue, token.expiresAt)
    }

    companion object {
        const val REGISTRATION = "keycloak"
    }
}
