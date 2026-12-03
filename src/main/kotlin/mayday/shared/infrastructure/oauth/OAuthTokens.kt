package mayday.shared.infrastructure.oauth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.http.converter.FormHttpMessageConverter
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient
import org.springframework.security.oauth2.client.endpoint.RestClientTokenExchangeTokenResponseClient
import org.springframework.security.oauth2.client.endpoint.TokenExchangeGrantRequest
import org.springframework.security.oauth2.core.OAuth2AuthorizationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter
import org.springframework.util.MultiValueMap
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration

/** The token endpoint refused the request. [status] is the HTTP status. */
class TokenEndpointError(val status: Int, error: OAuth2Error) : OAuth2AuthorizationException(error)

/**
 * The one OAuth 2.0 token client of Mayday: the Spring Security token response clients on one shared HTTP client.
 * Token endpoint errors become [TokenEndpointError] with the HTTP status and the OAuth error.
 */
class OAuthTokens(http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
    private val rest: RestClient = RestClient.builder()
        .requestFactory(JdkClientHttpRequestFactory(http).apply { setReadTimeout(Duration.ofSeconds(10)) })
        .messageConverters { it.add(0, FormHttpMessageConverter()); it.add(0, OAuth2AccessTokenResponseHttpMessageConverter()) }
        .defaultStatusHandler({ it.isError }) { _, response -> throw error(response.statusCode.value(), response.body.readAllBytes().decodeToString()) }
        .build()

    private val exchange = RestClientTokenExchangeTokenResponseClient().apply { setRestClient(rest) }

    fun clientCredentials(request: OAuth2ClientCredentialsGrantRequest, customize: (MultiValueMap<String, String>) -> Unit = {}): OAuth2AccessTokenResponse =
        RestClientClientCredentialsTokenResponseClient().apply { setRestClient(rest); setParametersCustomizer(customize) }.getTokenResponse(request)

    fun exchange(request: TokenExchangeGrantRequest, customize: ((MultiValueMap<String, String>) -> Unit)? = null): OAuth2AccessTokenResponse =
        if (customize == null) exchange.getTokenResponse(request)
        else RestClientTokenExchangeTokenResponseClient().apply { setRestClient(rest); setParametersCustomizer(customize) }.getTokenResponse(request)

    private fun error(status: Int, body: String): TokenEndpointError {
        val json = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        fun text(key: String) = (json?.get(key) as? JsonPrimitive)?.content
        return TokenEndpointError(status, OAuth2Error(text("error") ?: "http_$status", text("error_description"), null))
    }
}
