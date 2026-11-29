package mayday.adapters.telemetry

import kotlinx.coroutines.future.await
import mayday.MaydayProperties
import mayday.adapters.auth.Authenticator
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Unavailable
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import mayday.infrastructure.telemetry.TelemetryConfiguration

/**
 * Relays OTLP/HTTP traces of the web interface to the collector (MAYDAY_OTEL_BROWSER=true). The page may call only its
 * own origin (CSP connect-src 'self'), so it cannot send to the collector itself. Signed-in users only. See docs/observability.md.
 */
@RestController
class BrowserTraces(props: MaydayProperties, private val auth: Authenticator) {
    private val target: URI? = props.telemetry.takeIf { it.browser && it.endpoint.isNotBlank() }
        ?.let { URI(TelemetryConfiguration.signalUrl(it.endpoint, true, "traces")) }
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()

    @PostMapping(PATH)
    suspend fun traces(
        @RequestBody(required = false) body: ByteArray?,
        @RequestHeader(HttpHeaders.CONTENT_TYPE, required = false) contentType: String?,
        @RequestHeader(HttpHeaders.AUTHORIZATION, required = false) authorization: String?,
        @RequestHeader(HttpHeaders.COOKIE, required = false) cookie: String?,
        @RequestHeader("X-Requested-With", required = false) requestedWith: String?,
    ): ResponseEntity<String> {
        auth.principalForHttp(authorization, cookie, mutating = true, requestedWith = requestedWith)
        val url = target ?: throw NotFound("Browser tracing")
        val type = contentType?.substringBefore(';')?.trim()?.lowercase()
        if (type != "application/json" && type != "application/x-protobuf") throw Invalid("Send OTLP as application/json or application/x-protobuf")
        if (body == null || body.isEmpty()) throw Invalid("The request has no spans")
        if (body.size > MAX_BYTES) throw ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Send at most $MAX_BYTES bytes in one request")
        val req = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5)).header(HttpHeaders.CONTENT_TYPE, type)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build()
        val status = runCatching { client.sendAsync(req, HttpResponse.BodyHandlers.discarding()).await().statusCode() }.getOrDefault(0)
        if (status !in 200..299) throw Unavailable("The trace collector did not accept the spans")
        return ResponseEntity.accepted().build()
    }

    companion object {
        const val PATH = "/telemetry/v1/traces"
        const val MAX_BYTES = 256 * 1024
    }
}
