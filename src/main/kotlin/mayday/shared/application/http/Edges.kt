package mayday.shared.application.http

import jakarta.servlet.http.HttpServletRequest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.primary.Alerts
import mayday.organization.domain.model.Principal
import mayday.shared.application.mcp.McpServer
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Invalid
import mayday.shared.infrastructure.json.AlertSignalJson
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.json.toDomain
import mayday.shared.infrastructure.json.toJson
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.ErrorResponse
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.util.logging.Level
import java.util.logging.Logger

private inline fun <reified T> json(
    value: T,
    status: HttpStatus = HttpStatus.OK,
): ResponseEntity<String> =
    ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(JSON.encodeToString(serializer<T>(), value))

fun errorBody(
    code: String,
    message: String,
) = JSON.encodeToString(
    JsonElement.serializer(),
    buildJsonObject {
        put("error", code)
        put("message", message)
    },
)

private inline fun <reified T> decode(body: String?): T {
    if (body.isNullOrBlank()) throw Invalid("A JSON body is required")
    return try {
        JSON.decodeFromString(serializer<T>(), body)
    } catch (e: DomainException) {
        throw e
    } catch (e: IllegalArgumentException) {
        throw Invalid("Invalid JSON: ${e.message?.lineSequence()?.firstOrNull()?.take(200)}")
    }
}

@Serializable private data class BatchError(
    val index: Int,
    val error: String,
    val message: String,
)

@Serializable private data class BatchResult(
    val created: Int,
    val updated: Int,
    val rejected: Int,
    val errors: List<BatchError>,
)

/** Alerts in one Alertmanager request. A larger batch is refused whole (413), so one request cannot hold the intake. */
private const val MAX_BATCH = 1000

/** Errors of one alert in a batch. Alertmanager does not retry a 4xx answer, so these skip the alert and keep the others. */
private val REJECTED = setOf("invalid", "not_found", "forbidden")

/** MCP server (Streamable HTTP, JSON responses) and alert intake for monitoring systems. */
@RestController
class IntegrationEndpoints(
    private val alerts: Alerts,
    private val mcpServer: McpServer,
) {
    @PostMapping("/mcp")
    suspend fun mcp(
        @RequestBody(required = false) body: String?,
        @AuthenticationPrincipal principal: Principal,
    ): ResponseEntity<String> {
        val msg = runCatching { JSON.parseToJsonElement(body.orEmpty()) }.getOrElse { throw Invalid("Parse error") }
        val out = mcpServer.handle(principal, msg) ?: return ResponseEntity.accepted().build()
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(JSON.encodeToString(JsonElement.serializer(), out))
    }

    @GetMapping("/mcp")
    fun mcpStream(): ResponseEntity<String> =
        ResponseEntity
            .status(HttpStatus.METHOD_NOT_ALLOWED)
            .header(HttpHeaders.ALLOW, "POST")
            .contentType(
                MediaType.APPLICATION_JSON,
            ).body(errorBody("method_not_allowed", "This server does not open a server-to-client stream"))

    @PostMapping("/api/v1/alerts")
    suspend fun ingest(
        @RequestBody(required = false) body: String?,
        @AuthenticationPrincipal principal: Principal,
    ): ResponseEntity<String> {
        val res = alerts.ingest(decode<AlertSignalJson>(body).toDomain())
        return json(res.toJson(), if (res.created) HttpStatus.CREATED else HttpStatus.OK)
    }

    /** Prometheus Alertmanager webhook. The team comes from ?team=, the "team" label or an alert definition. */
    @PostMapping("/api/v1/integrations/alertmanager")
    suspend fun alertmanager(
        @RequestBody(required = false) body: String?,
        @RequestParam(required = false) team: String?,
        @AuthenticationPrincipal principal: Principal,
    ) = batch(decode<AlertmanagerWebhook>(body).alerts) { it.toSignal(team) }

    /** Grafana alerting webhook contact point. The panel or dashboard link becomes the source link. */
    @PostMapping("/api/v1/integrations/grafana")
    suspend fun grafana(
        @RequestBody(required = false) body: String?,
        @RequestParam(required = false) team: String?,
        @AuthenticationPrincipal principal: Principal,
    ) = batch(decode<GrafanaWebhook>(body).alerts) { it.toSignal(team) }

    /** The Alertmanager API v2 for the Loki ruler: set its alertmanager_url to /api/v1/integrations/loki. */
    @PostMapping("/api/v1/integrations/loki/api/v2/alerts")
    suspend fun loki(
        @RequestBody(required = false) body: String?,
        @RequestParam(required = false) team: String?,
        @AuthenticationPrincipal principal: Principal,
    ): ResponseEntity<String> {
        val now = Instant.now()
        return batch(decode<List<PostableAlert>>(body)) { it.toSignal(team, now) }
    }

    private suspend fun <T> batch(
        batch: List<T>,
        signal: (T) -> AlertSignal,
    ): ResponseEntity<String> {
        if (batch.size > MAX_BATCH) throw ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "At most $MAX_BATCH alerts in one request")
        var created = 0
        var updated = 0
        val errors = ArrayList<BatchError>()
        var first: DomainException? = null
        batch.forEachIndexed { i, el ->
            try {
                val res = alerts.ingest(signal(el))
                if (res.created) created++ else updated++
            } catch (e: DomainException) {
                if (e.code !in REJECTED) throw e
                errors += BatchError(i, e.code, e.message ?: e.code)
                if (first == null) first = e
            }
        }
        if (errors.size == batch.size) first?.let { throw it }
        return json(BatchResult(created, updated, errors.size, errors))
    }
}

/** Every HTTP error has the body {"error": code, "message": text}. */
@RestControllerAdvice
class HttpErrors {
    private val log = Logger.getLogger("mayday.http")

    @ExceptionHandler(DomainException::class)
    fun domain(
        e: DomainException,
        request: HttpServletRequest,
    ): ResponseEntity<String> {
        request.setAttribute(AuditFilter.REASON, e.code)
        val r = ResponseEntity.status(statusOf(e.code)).contentType(MediaType.APPLICATION_JSON)
        // Overload is temporary: monitoring tools retry the alert instead of dropping it.
        if (e.code == "unavailable" || e.code == "resource_exhausted") r.header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
        return r.body(errorBody(e.code, e.message ?: e.code))
    }

    /** Spring MVC errors: unknown path or file, wrong method or content type, missing parameter, refused alert batch. */
    private fun web(e: ErrorResponse): ResponseEntity<String> {
        val code = if (e.statusCode.value() == 415) "invalid" else codeOf(e.statusCode.value())
        val message = (e as? ResponseStatusException)?.reason ?: e.body.detail ?: code
        return ResponseEntity.status(e.statusCode).contentType(MediaType.APPLICATION_JSON).body(errorBody(code, message))
    }

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun unreadable(): ResponseEntity<String> =
        ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body(errorBody("invalid", "Invalid request"))

    @ExceptionHandler(Exception::class)
    fun other(e: Exception): ResponseEntity<String> {
        if (e is ErrorResponse) return web(e)
        log.log(Level.SEVERE, "Request failed", e)
        return ResponseEntity
            .status(HttpStatus.INTERNAL_SERVER_ERROR)
            .contentType(MediaType.APPLICATION_JSON)
            .body(errorBody("internal", "Something went wrong. The error is logged."))
    }

    companion object {
        const val RETRY_AFTER_SECONDS = "2"

        fun codeOf(status: Int) =
            when (status) {
                404 -> "not_found"
                405 -> "method_not_allowed"
                401 -> "unauthenticated"
                403 -> "forbidden"
                503 -> "unavailable"
                429 -> "resource_exhausted"
                in 400..499 -> "invalid"
                else -> "internal"
            }

        fun statusOf(code: String) =
            when (code) {
                "not_found" -> HttpStatus.NOT_FOUND
                "forbidden", "locked" -> HttpStatus.FORBIDDEN
                "conflict" -> HttpStatus.CONFLICT
                "unauthenticated" -> HttpStatus.UNAUTHORIZED
                "unavailable" -> HttpStatus.SERVICE_UNAVAILABLE
                "resource_exhausted" -> HttpStatus.TOO_MANY_REQUESTS
                else -> HttpStatus.BAD_REQUEST
            }
    }
}
