package mayday.shared.infrastructure.credentials

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import mayday.connections.domain.model.CredentialMode
import mayday.shared.infrastructure.credentials.CredentialProvider
import mayday.shared.infrastructure.credentials.CredentialProviderFactory
import mayday.connections.domain.model.CredentialSpec
import mayday.shared.infrastructure.credentials.GatewayError
import mayday.connections.domain.model.OAuthGrant
import mayday.connections.domain.model.RESERVED_TOKEN_PARAMS
import mayday.shared.infrastructure.credentials.StaticCredential
import mayday.shared.domain.secondary.SpanKind
import mayday.shared.domain.secondary.Telemetry
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest
import org.springframework.security.oauth2.client.endpoint.TokenExchangeGrantRequest
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.ClientRegistrations
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.OAuth2AuthorizationException
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.util.MultiValueMap
import mayday.shared.infrastructure.oauth.OAuthTokens
import mayday.shared.infrastructure.oauth.TokenEndpointError

/** One shared provider per spec, so concurrent agent runs reuse one token. */
class Credentials(
    private val tokens: OAuthTokens = OAuthTokens(),
    private val telemetry: Telemetry = Telemetry.noop,
    private val clock: () -> Instant = Instant::now,
) : CredentialProviderFactory {
    private val providers = ConcurrentHashMap<CredentialSpec, CredentialProvider>()

    override fun create(spec: CredentialSpec): CredentialProvider = providers.computeIfAbsent(spec) {
        when (it.mode) {
            CredentialMode.NONE -> StaticCredential("")
            CredentialMode.STATIC -> StaticCredential(it.staticSecret)
            CredentialMode.OAUTH2 -> OAuth2Credential(it, tokens, telemetry, clock)
            CredentialMode.FILE -> FileCredential(it, telemetry)
        }
    }
}

/**
 * Token from any standard OAuth 2.0 authorization server, through the Spring Security OAuth2 client.
 * - Endpoint: [CredentialSpec.tokenUrl], or the issuer metadata (`ClientRegistrations.fromIssuerLocation`).
 * - Grant: client credentials (secret, or the assertion file as JWT client assertion, RFC 7523) or token exchange
 *   (RFC 8693, the assertion file is the subject token).
 * - Lifetime: `expires_in`, else the `exp` claim when the token is a JWT, else 5 minutes.
 * The assertion file is read again on every fetch because the platform rotates it.
 */
class OAuth2Credential(
    private val spec: CredentialSpec,
    private val tokens: OAuthTokens,
    private val telemetry: Telemetry,
    private val clock: () -> Instant,
) : CredentialProvider {
    private class Cached(val token: String, val expiresAt: Instant, val refreshAt: Instant)

    @Volatile private var cached: Cached? = null
    private val mutex = Mutex()
    @Volatile private var registration: ClientRegistration? = null

    override suspend fun token(): String {
        cached?.let { if (clock().isBefore(it.refreshAt)) return it.token }
        return mutex.withLock {
            val current = cached
            val now = clock()
            if (current != null && now.isBefore(current.refreshAt)) return@withLock current.token
            try {
                fetch().also { cached = it }.token
            } catch (e: GatewayError) {
                if (current == null || !now.isBefore(current.expiresAt)) throw e
                cached = Cached(current.token, current.expiresAt, minOf(current.expiresAt, now.plus(RETRY_AFTER_FAILURE)))
                current.token
            }
        }
    }

    override fun invalidate() {
        cached = null
    }

    private suspend fun registration(): ClientRegistration = registration ?: withContext(Dispatchers.IO) {
        val builder = if (spec.tokenUrl.isNotEmpty()) {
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
            .authorizationGrantType(if (spec.grant == OAuthGrant.TOKEN_EXCHANGE) AuthorizationGrantType.TOKEN_EXCHANGE else AuthorizationGrantType.CLIENT_CREDENTIALS)
            .apply { if (spec.scope.isNotEmpty()) scope(spec.scope.split(' ').filter { it.isNotBlank() }) }
            .build()
            .also { registration = it }
    }

    private suspend fun fetch(): Cached {
        val reg = registration()
        val uri = URI(reg.providerDetails.tokenUri)
        return telemetry.span(
            "credential.fetch",
            mapOf(
                "mayday.credential.mode" to "oauth2",
                "mayday.credential.grant" to spec.grant.name.lowercase(),
                "mayday.credential.client_auth" to clientAuthentication(),
                "server.address" to uri.host,
                "server.port" to (if (uri.port > 0) uri.port else if (uri.scheme == "http") 80 else 443),
            ),
            SpanKind.CLIENT,
        ) { span ->
            try {
                val response = withContext(Dispatchers.IO) {
                    try {
                        when (spec.grant) {
                            OAuthGrant.CLIENT_CREDENTIALS -> {
                                if (clientAuthentication() == "none") throw GatewayError(0, "The client credentials grant needs a client secret or an assertion file")
                                tokens.clientCredentials(OAuth2ClientCredentialsGrantRequest(reg), ::customize)
                            }
                            OAuthGrant.TOKEN_EXCHANGE -> {
                                if (spec.assertionFile.isEmpty()) throw GatewayError(0, "Token exchange needs an assertion file with the subject token")
                                tokens.exchange(TokenExchangeGrantRequest(reg, subjectToken(), null), ::customize)
                            }
                        }
                    } catch (e: TokenEndpointError) {
                        val reason = listOfNotNull(e.error.errorCode, e.error.description).joinToString(": ")
                        throw GatewayError(e.status, "The token endpoint ${uri.host} answered HTTP ${e.status}: ${reason.take(500)}")
                    } catch (e: OAuth2AuthorizationException) {
                        throw GatewayError(0, "The token endpoint ${uri.host} is not reachable or answered no valid token (${e.error.errorCode})")
                    }
                }
                span.set("http.response.status_code", 200)
                val token = response.accessToken.tokenValue
                val issued = response.accessToken.issuedAt ?: Instant.now()
                val expiry = response.accessToken.expiresAt?.takeIf { Duration.between(issued, it) > Duration.ofSeconds(1) }
                val now = clock()
                val expiresAt = expiry?.let { now.plus(Duration.between(issued, it)) } ?: jwtExpiry(token) ?: now.plus(DEFAULT_LIFETIME)
                val lifetime = Duration.between(now, expiresAt).coerceAtLeast(Duration.ZERO)
                span.set("mayday.credential.expires_in", lifetime.seconds)
                Cached(token, expiresAt, expiresAt.minus(refreshMargin(lifetime)))
            } catch (e: GatewayError) {
                if (e.status > 0) span.set("http.response.status_code", e.status)
                span.fail(e.message ?: "token fetch failed")
                throw e
            }
        }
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

    private fun subjectToken(): Jwt = Jwt.withTokenValue(readFileBlocking(spec.assertionFile, "assertion file")).header("alg", "none").claim("sub", "subject").build()

    private fun clientAuthenticationMethod(): ClientAuthenticationMethod = when (clientAuthentication()) {
        "basic" -> ClientAuthenticationMethod.CLIENT_SECRET_BASIC
        "post" -> ClientAuthenticationMethod.CLIENT_SECRET_POST
        else -> ClientAuthenticationMethod.NONE
    }

    /** How the client authenticates: basic, post, assertion or none (public client). */
    private fun clientAuthentication(): String = when {
        spec.clientSecret.isNotEmpty() -> spec.clientAuth.name.lowercase()
        spec.grant == OAuthGrant.CLIENT_CREDENTIALS && spec.assertionFile.isNotEmpty() -> "assertion"
        else -> "none"
    }

    companion object {
        private const val REGISTRATION = "mayday-gateway"
        private val DEFAULT_LIFETIME: Duration = Duration.ofMinutes(5)
        private val RETRY_AFTER_FAILURE: Duration = Duration.ofSeconds(5)

        /** max(30 s, min(5 min, 20 % of the lifetime)), but never more than half of the lifetime. */
        fun refreshMargin(lifetime: Duration): Duration =
            maxOf(Duration.ofSeconds(30), minOf(Duration.ofMinutes(5), lifetime.dividedBy(5))).coerceAtMost(lifetime.dividedBy(2))

        private fun httpUri(s: String): URI? = runCatching { URI(s) }.getOrNull()?.takeIf { it.host != null && it.scheme in setOf("http", "https") }

        /** The `exp` claim of a JWT access token. The signature is not checked: the value only schedules the refresh. */
        internal fun jwtExpiry(token: String): Instant? {
            val parts = token.split('.')
            if (parts.size != 3) return null
            val claims = runCatching { Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(parts[1].trimEnd('=')))).jsonObject }.getOrNull()
            return claims?.str("exp")?.toDoubleOrNull()?.let { Instant.ofEpochSecond(it.toLong()) }
        }
        private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.content
    }
}

/** A token that another process writes to a file. Read again when the modification time changes or after [invalidate]. */
class FileCredential(private val spec: CredentialSpec, private val telemetry: Telemetry) : CredentialProvider {
    private class Cached(val token: String, val modified: FileTime)

    @Volatile private var cached: Cached? = null
    private val path: Path = Path.of(spec.tokenFile)

    override suspend fun token(): String = withContext(Dispatchers.IO) {
        val modified = try {
            Files.getLastModifiedTime(path)
        } catch (_: IOException) {
            throw GatewayError(0, "The token file ${spec.tokenFile} does not exist or is not readable")
        }
        cached?.takeIf { it.modified == modified }?.let { return@withContext it.token }
        telemetry.span("credential.fetch", mapOf("mayday.credential.mode" to "file"), SpanKind.INTERNAL) { span ->
            val token = runCatching { readFile(spec.tokenFile, "token file") }.onFailure { span.fail(it.message ?: "read failed") }.getOrThrow()
            cached = Cached(token, modified)
            token
        }
    }

    override fun invalidate() {
        cached = null
    }
}

private suspend fun readFile(file: String, what: String): String = withContext(Dispatchers.IO) { readFileBlocking(file, what) }

private fun readFileBlocking(file: String, what: String): String {
    val content = try {
        Files.readString(Path.of(file)).trim()
    } catch (_: NoSuchFileException) {
        throw GatewayError(0, "The $what $file does not exist")
    } catch (e: IOException) {
        throw GatewayError(0, "The $what $file is not readable (${e.javaClass.simpleName})")
    }
    return content.ifEmpty { throw GatewayError(0, "The $what $file is empty") }
}
