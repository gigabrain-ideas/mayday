package mayday.shared.infrastructure.credentials

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import mayday.agents.domain.model.CredentialMode
import mayday.agents.domain.model.CredentialSpec
import mayday.agents.domain.model.OAuthGrant
import mayday.agents.domain.model.RESERVED_TOKEN_PARAMS
import mayday.shared.domain.secondary.SpanKind
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.infrastructure.oauth.OAuthTokens
import mayday.shared.infrastructure.oauth.TokenEndpointError
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager
import org.springframework.security.oauth2.client.ClientCredentialsOAuth2AuthorizedClientProvider
import org.springframework.security.oauth2.client.DelegatingOAuth2AuthorizedClientProvider
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient
import org.springframework.security.oauth2.client.TokenExchangeOAuth2AuthorizedClientProvider
import org.springframework.security.oauth2.client.endpoint.AbstractOAuth2AuthorizationGrantRequest
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.registration.ClientRegistrations
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.OAuth2AuthorizationException
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.util.MultiValueMap
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** One shared provider per spec, so concurrent agent runs reuse one token. */
class Credentials(
    private val tokens: OAuthTokens = OAuthTokens(),
    private val telemetry: Telemetry = Telemetry.noop,
    private val clock: Clock = Clock.systemUTC(),
) : CredentialProviderFactory {
    private val providers = ConcurrentHashMap<CredentialSpec, CredentialProvider>()

    override fun create(spec: CredentialSpec): CredentialProvider =
        providers.computeIfAbsent(spec) {
            when (it.mode) {
                CredentialMode.NONE -> StaticCredential("")
                CredentialMode.STATIC -> StaticCredential(it.staticSecret)
                CredentialMode.OAUTH2 -> OAuth2Credential(it, tokens, telemetry, clock)
                CredentialMode.FILE -> FileCredential(it, telemetry)
            }
        }
}

/**
 * Token from any standard OAuth 2.0 authorization server, through the Spring Security OAuth2 client manager.
 * - Endpoint: [CredentialSpec.tokenUrl], or the issuer metadata (`ClientRegistrations.fromIssuerLocation`).
 * - Grant: client credentials (secret, or the assertion file as JWT client assertion, RFC 7523) or token exchange
 *   (RFC 8693, the assertion file is the subject token).
 * - Lifetime: `expires_in`, else the `exp` claim when the token is a JWT, else 5 minutes.
 * - Refresh: Spring fetches a new token [SKEW] before the old one expires. When that fails, the old token serves until it expires.
 * The assertion file is read again on every fetch because the platform rotates it.
 */
class OAuth2Credential(
    private val spec: CredentialSpec,
    private val tokens: OAuthTokens,
    private val telemetry: Telemetry,
    private val clock: Clock,
) : CredentialProvider {
    private val mutex = Mutex()

    @Volatile private var registration: ClientRegistration? = null
    private val registrations = ClientRegistrationRepository { id -> registration?.takeIf { it.registrationId == id } }
    private val clients = InMemoryOAuth2AuthorizedClientService(registrations)
    private val manager =
        AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, clients).apply {
            setAuthorizedClientProvider(
                DelegatingOAuth2AuthorizedClientProvider(
                    ClientCredentialsOAuth2AuthorizedClientProvider().apply {
                        setAccessTokenResponseClient(withLifetime(tokens.clientCredentials(::customize)))
                        setClock(clock)
                        setClockSkew(SKEW)
                    },
                    TokenExchangeOAuth2AuthorizedClientProvider().apply {
                        setAccessTokenResponseClient(withLifetime(tokens.exchange(::customize)))
                        setSubjectTokenResolver { subjectToken() }
                        setClock(clock)
                        setClockSkew(SKEW)
                    },
                ),
            )
        }

    override suspend fun token(): String =
        mutex.withLock {
            stored()?.takeIf { it.expiresAt?.minus(SKEW)?.isAfter(clock.instant()) == true }?.let { return@withLock it.tokenValue }
            val reg = registration()
            try {
                fetch(reg)
            } catch (e: GatewayError) {
                stored()?.takeIf { it.expiresAt?.isAfter(clock.instant()) == true }?.tokenValue ?: throw e
            }
        }

    override fun invalidate() {
        registration?.let { clients.removeAuthorizedClient(it.registrationId, PRINCIPAL) }
    }

    private fun stored(): OAuth2AccessToken? =
        registration?.let { clients.loadAuthorizedClient<OAuth2AuthorizedClient>(it.registrationId, PRINCIPAL) }?.accessToken

    private suspend fun registration(): ClientRegistration =
        registration ?: withContext(Dispatchers.IO) {
            val builder =
                if (spec.tokenUrl.isNotEmpty()) {
                    if (httpUri(spec.tokenUrl) == null) throw GatewayError(0, "The token URL '${spec.tokenUrl}' is not a valid http(s) URL")
                    ClientRegistration.withRegistrationId(REGISTRATION).tokenUri(spec.tokenUrl)
                } else {
                    val issuer = spec.issuer.trimEnd('/')
                    val host = httpUri(issuer)?.host ?: throw GatewayError(0, "OAuth2 needs a token URL or an http(s) issuer")
                    telemetry.span("credential.discover", mapOf("server.address" to host), SpanKind.CLIENT) { span ->
                        try {
                            ClientRegistrations.fromIssuerLocation(issuer).registrationId(REGISTRATION)
                        } catch (e: RuntimeException) {
                            span.fail("no valid metadata")
                            throw GatewayError(0, "The issuer $host has no valid OAuth 2.0 metadata (${e.javaClass.simpleName})")
                        }
                    }
                }
            builder
                .clientId(spec.clientId.ifEmpty { "mayday" })
                .clientSecret(spec.clientSecret)
                .clientAuthenticationMethod(clientAuthenticationMethod())
                .authorizationGrantType(
                    if (spec.grant ==
                        OAuthGrant.TOKEN_EXCHANGE
                    ) {
                        AuthorizationGrantType.TOKEN_EXCHANGE
                    } else {
                        AuthorizationGrantType.CLIENT_CREDENTIALS
                    },
                ).apply { if (spec.scope.isNotEmpty()) scope(spec.scope.split(' ').filter { it.isNotBlank() }) }
                .build()
                .also { registration = it }
        }

    private suspend fun fetch(reg: ClientRegistration): String {
        val uri = URI(reg.providerDetails.tokenUri)
        return telemetry.span(
            "credential.fetch",
            mapOf(
                "mayday.credential.mode" to "oauth2",
                "mayday.credential.grant" to spec.grant.name.lowercase(),
                "mayday.credential.client_auth" to clientAuthentication(),
                "server.address" to uri.host,
                "server.port" to (
                    if (uri.port > 0) {
                        uri.port
                    } else if (uri.scheme == "http") {
                        80
                    } else {
                        443
                    }
                ),
            ),
            SpanKind.CLIENT,
        ) { span ->
            try {
                when (spec.grant) {
                    OAuthGrant.CLIENT_CREDENTIALS -> {
                        if (clientAuthentication() ==
                            "none"
                        ) {
                            throw GatewayError(0, "The client credentials grant needs a client secret or an assertion file")
                        }
                    }

                    OAuthGrant.TOKEN_EXCHANGE -> {
                        if (spec.assertionFile.isEmpty()) {
                            throw GatewayError(
                                0,
                                "Token exchange needs an assertion file with the subject token",
                            )
                        }
                    }
                }
                val token =
                    withContext(Dispatchers.IO) {
                        try {
                            manager
                                .authorize(
                                    OAuth2AuthorizeRequest.withClientRegistrationId(reg.registrationId).principal(PRINCIPAL).build(),
                                )!!
                                .accessToken
                        } catch (e: OAuth2AuthorizationException) {
                            val endpoint =
                                generateSequence<Throwable>(e) { it.cause }.filterIsInstance<TokenEndpointError>().firstOrNull()
                                    ?: throw GatewayError(
                                        0,
                                        "The token endpoint ${uri.host} is not reachable or answered no valid token (${e.error.errorCode})",
                                    )
                            val reason = listOfNotNull(endpoint.error.errorCode, endpoint.error.description).joinToString(": ")
                            throw GatewayError(
                                endpoint.status,
                                "The token endpoint ${uri.host} answered HTTP ${endpoint.status}: ${reason.take(500)}",
                            )
                        }
                    }
                span.set("http.response.status_code", 200)
                span.set("mayday.credential.expires_in", Duration.between(token.issuedAt, token.expiresAt).seconds)
                token.tokenValue
            } catch (e: GatewayError) {
                if (e.status > 0) span.set("http.response.status_code", e.status)
                span.fail(e.message ?: "token fetch failed")
                throw e
            }
        }
    }

    /** A response without `expires_in` lives until the `exp` claim of a JWT access token, else [DEFAULT_LIFETIME]. */
    private fun <T : AbstractOAuth2AuthorizationGrantRequest> withLifetime(client: OAuth2AccessTokenResponseClient<T>) =
        OAuth2AccessTokenResponseClient<T> { request ->
            val response = client.getTokenResponse(request)
            val token = response.accessToken
            if (Duration.between(token.issuedAt, token.expiresAt) > Duration.ofSeconds(1)) return@OAuth2AccessTokenResponseClient response
            val lifetime =
                jwtExpiry(token.tokenValue)?.let { Duration.between(clock.instant(), it) }?.takeIf { !it.isNegative } ?: DEFAULT_LIFETIME
            OAuth2AccessTokenResponse.withResponse(response).expiresIn(lifetime.seconds).build()
        }

    /** Adds the extra token parameters and the JWT client assertion (RFC 7523) to the form. */
    private fun customize(form: MultiValueMap<String, String>) {
        spec.tokenParams.forEach { (k, v) -> if (k.lowercase() !in RESERVED_TOKEN_PARAMS) form.set(k, v) }
        if (spec.grant == OAuthGrant.TOKEN_EXCHANGE && "requested_token_type" !in spec.tokenParams) form.remove("requested_token_type")
        if (spec.clientId.isEmpty()) form.remove("client_id")
        if (clientAuthentication() == "assertion") {
            form.set("client_id", spec.clientId)
            form.set("client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer")
            form.set("client_assertion", readFileBlocking(spec.assertionFile, "assertion file"))
        }
    }

    private fun subjectToken(): Jwt =
        Jwt
            .withTokenValue(readFileBlocking(spec.assertionFile, "assertion file"))
            .header("alg", "none")
            .claim("sub", "subject")
            .build()

    private fun clientAuthenticationMethod(): ClientAuthenticationMethod =
        when (clientAuthentication()) {
            "basic" -> ClientAuthenticationMethod.CLIENT_SECRET_BASIC
            "post" -> ClientAuthenticationMethod.CLIENT_SECRET_POST
            else -> ClientAuthenticationMethod.NONE
        }

    /** How the client authenticates: basic, post, assertion or none (public client). */
    private fun clientAuthentication(): String =
        when {
            spec.clientSecret.isNotEmpty() -> spec.clientAuth.name.lowercase()
            spec.grant == OAuthGrant.CLIENT_CREDENTIALS && spec.assertionFile.isNotEmpty() -> "assertion"
            else -> "none"
        }

    companion object {
        private const val REGISTRATION = "mayday-gateway"
        private const val PRINCIPAL = "mayday"
        private val DEFAULT_LIFETIME: Duration = Duration.ofMinutes(5)
        val SKEW: Duration = Duration.ofSeconds(60)

        private fun httpUri(s: String): URI? =
            runCatching { URI(s) }.getOrNull()?.takeIf {
                it.host != null &&
                    it.scheme in setOf("http", "https")
            }

        /** The `exp` claim of a JWT access token. The signature is not checked: the value only schedules the refresh. */
        internal fun jwtExpiry(token: String): Instant? {
            val parts = token.split('.')
            if (parts.size != 3) return null
            val claims =
                runCatching {
                    Json
                        .parseToJsonElement(
                            String(Base64.getUrlDecoder().decode(parts[1].trimEnd('='))),
                        ).jsonObject
                }.getOrNull()
            return claims?.str("exp")?.toDoubleOrNull()?.let { Instant.ofEpochSecond(it.toLong()) }
        }

        private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.content
    }
}

/** A token that another process writes to a file. Read again when the modification time changes or after [invalidate]. */
class FileCredential(
    private val spec: CredentialSpec,
    private val telemetry: Telemetry,
) : CredentialProvider {
    private class Cached(
        val token: String,
        val modified: FileTime,
    )

    @Volatile private var cached: Cached? = null
    private val path: Path = Path.of(spec.tokenFile)

    override suspend fun token(): String =
        withContext(Dispatchers.IO) {
            val modified =
                try {
                    Files.getLastModifiedTime(path)
                } catch (_: IOException) {
                    throw GatewayError(0, "The token file ${spec.tokenFile} does not exist or is not readable")
                }
            cached?.takeIf { it.modified == modified }?.let { return@withContext it.token }
            telemetry.span("credential.fetch", mapOf("mayday.credential.mode" to "file"), SpanKind.INTERNAL) { span ->
                val token =
                    runCatching {
                        readFile(
                            spec.tokenFile,
                            "token file",
                        )
                    }.onFailure { span.fail(it.message ?: "read failed") }.getOrThrow()
                cached = Cached(token, modified)
                token
            }
        }

    override fun invalidate() {
        cached = null
    }
}

private suspend fun readFile(
    file: String,
    what: String,
): String = withContext(Dispatchers.IO) { readFileBlocking(file, what) }

private fun readFileBlocking(
    file: String,
    what: String,
): String {
    val content =
        try {
            Files.readString(Path.of(file)).trim()
        } catch (_: NoSuchFileException) {
            throw GatewayError(0, "The $what $file does not exist")
        } catch (e: IOException) {
            throw GatewayError(0, "The $what $file is not readable (${e.javaClass.simpleName})")
        }
    return content.ifEmpty { throw GatewayError(0, "The $what $file is empty") }
}
