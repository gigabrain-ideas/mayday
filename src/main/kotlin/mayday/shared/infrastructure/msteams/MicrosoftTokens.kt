package mayday.shared.infrastructure.msteams

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mayday.shared.infrastructure.oauth.OAuthTokens
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager
import org.springframework.security.oauth2.client.ClientCredentialsOAuth2AuthorizedClientProvider
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.OAuth2AuthorizationException

/** An API of Microsoft that takes the token of the bot. */
enum class MicrosoftApi(
    val scope: String,
) {
    /** Sends messages to Teams. */
    CONNECTOR("https://api.botframework.com/.default"),

    /** Knows the people of the organization. */
    GRAPH("https://graph.microsoft.com/.default"),
}

/** The access tokens of the bot from Microsoft Entra. Spring keeps each token until shortly before it expires. */
class MicrosoftTokens(
    teams: MsTeamsProperties,
) {
    private val registrations = InMemoryClientRegistrationRepository(MicrosoftApi.entries.map { teams.registration(it) })
    private val manager =
        AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, InMemoryOAuth2AuthorizedClientService(registrations)).apply {
            setAuthorizedClientProvider(
                ClientCredentialsOAuth2AuthorizedClientProvider().apply { setAccessTokenResponseClient(OAuthTokens().clientCredentials()) },
            )
        }

    suspend fun token(api: MicrosoftApi): String =
        withContext(Dispatchers.IO) {
            try {
                manager
                    .authorize(OAuth2AuthorizeRequest.withClientRegistrationId(api.name).principal("mayday").build())!!
                    .accessToken.tokenValue
            } catch (e: OAuth2AuthorizationException) {
                throw MsTeamsException("sign-in", e.error.errorCode, e)
            }
        }

    private fun MsTeamsProperties.registration(api: MicrosoftApi) =
        ClientRegistration
            .withRegistrationId(api.name)
            .tokenUri("${loginUrl.trim().trimEnd('/')}/${tenantId.trim()}/oauth2/v2.0/token")
            .clientId(appId.trim())
            .clientSecret(clientSecret.trim())
            .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
            .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
            .scope(api.scope)
            .build()
}
