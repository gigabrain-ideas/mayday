package mayday.organization.infrastructure.keycloak

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mayday.organization.domain.model.Delegation
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.client
import mayday.organization.domain.secondary.DelegationTokens
import mayday.organization.domain.services.CallerToken
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Unavailable
import mayday.shared.infrastructure.oauth.OAuthTokens
import org.springframework.beans.factory.ObjectProvider
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.client.OAuth2AuthorizationContext
import org.springframework.security.oauth2.client.TokenExchangeOAuth2AuthorizedClientProvider
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.OAuth2AuthorizationException
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.stereotype.Component

/**
 * Standard token exchange (RFC 8693) at Keycloak through the Spring Security token exchange provider, with Mayday's client registration
 * `keycloak` (`spring.security.oauth2.client.registration.keycloak.*`, grant type `urn:ietf:params:oauth:grant-type:token-exchange`).
 * The subject token is the access token of the current call, sent as an access token (Keycloak refuses the JWT token type). Each run gets a new token: its id (`jti`) binds the delegation to the run.
 */
@Component
class KeycloakDelegationTokens(
    private val registrations: ObjectProvider<ClientRegistrationRepository>,
    private val decoder: ObjectProvider<JwtDecoder>,
    tokens: OAuthTokens,
) : DelegationTokens {
    private val provider =
        TokenExchangeOAuth2AuthorizedClientProvider().apply {
            setAccessTokenResponseClient(tokens.exchange())
            setSubjectTokenResolver { context ->
                (context.principal as CallerToken).jwt?.let {
                    OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, it.tokenValue, it.issuedAt, it.expiresAt)
                }
            }
        }

    override suspend fun exchange(scopes: Set<TokenScope>): Delegation? {
        val caller = SecurityContextHolder.getContext().authentication as? CallerToken
        if (caller?.jwt == null) return null
        return withContext(Dispatchers.IO) {
            val registration =
                registrations.ifAvailable?.findByRegistrationId(REGISTRATION)
                    ?: throw Unavailable("Token exchange is not configured. Set the client registration '$REGISTRATION'.")
            val context =
                OAuth2AuthorizationContext
                    .withClientRegistration(ClientRegistration.withClientRegistration(registration).scope(scopes.map { it.scope }).build())
                    .principal(caller)
                    .build()
            val client =
                try {
                    provider.authorize(context)
                } catch (e: OAuth2AuthorizationException) {
                    throw Forbidden("The identity provider refused the delegation: ${e.error.errorCode}")
                } ?: throw Unavailable("The client registration '$REGISTRATION' does not use the token exchange grant")
            val token = client.accessToken
            val jwt = decoder.getObject().decode(token.tokenValue)
            Delegation(jwt.id ?: throw Unavailable("The identity provider issued a token without an id"), token.tokenValue, token.expiresAt)
        }
    }

    override fun issued(jwt: Jwt): Boolean {
        val exchanger = registrations.ifAvailable?.findByRegistrationId(REGISTRATION)?.clientId ?: return false
        return jwt.client == exchanger
    }

    companion object {
        const val REGISTRATION = "keycloak"
    }
}
