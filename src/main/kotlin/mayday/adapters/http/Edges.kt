package mayday.adapters.http

import mayday.infrastructure.json.AlertSignalJson
import mayday.infrastructure.json.toDomain
import mayday.infrastructure.json.toJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer
import mayday.adapters.mcp.McpServer
import mayday.adapters.security.Callers
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Invalid
import mayday.infrastructure.json.JSON
import mayday.shared.domain.model.Severity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.server.ServerWebExchange
import java.util.logging.Level
import java.util.logging.Logger
import mayday.alerting.ports.primary.Alerts

private inline fun <reified T> json(value: T, status: HttpStatus = HttpStatus.OK): ResponseEntity<String> =
    ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(JSON.encodeToString(serializer<T>(), value))

fun errorBody(code: String, message: String) = JSON.encodeToString(JsonElement.serializer(), buildJsonObject { put("error", code); put("message", message) })

private inline fun <reified T> decode(body: String?): T {
    if (body.isNullOrBlank()) throw Invalid("A JSON body is required")
    return try { JSON.decodeFromString(serializer<T>(), body) } catch (e: DomainException) { throw e } catch (e: IllegalArgumentException) {
        throw Invalid("Invalid JSON: ${e.message?.lineSequence()?.firstOrNull()?.take(200)}")
    }
}

@Serializable private data class BatchError(val index: Int, val error: String, val message: String)
@Serializable private data class BatchResult(val created: Int, val updated: Int, val rejected: Int, val errors: List<BatchError>)

/** Alerts in one Alertmanager request. A larger batch is refused whole (413), so one request cannot hold the intake. */
private const val MAX_BATCH = 1000

/** Errors of one alert in a batch. Alertmanager does not retry a 4xx answer, so these skip the alert and keep the others. */
private val REJECTED = setOf("invalid", "not_found", "forbidden")

/** MCP server (Streamable HTTP, JSON responses) and alert intake for monitoring systems. */
@RestController
class IntegrationEndpoints(private val alerts: Alerts, private val callers: Callers, private val mcpServer: McpServer) {
    @PostMapping("/mcp")
    suspend fun mcp(
        @RequestBody(required = false) body: String?,
        @AuthenticationPrincipal jwt: Jwt?,
    ): ResponseEntity<String> {
        val p = callers.of(jwt)
        val msg = runCatching { JSON.parseToJsonElement(body.orEmpty()) }.getOrElse { throw Invalid("Parse error") }
        val out = mcpServer.handle(p, msg) ?: return ResponseEntity.accepted().build()
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(JSON.encodeToString(JsonElement.serializer(), out))
    }

    @GetMapping("/mcp")
    fun mcpStream(): ResponseEntity<String> = ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST")
        .contentType(MediaType.APPLICATION_JSON).body(errorBody("method_not_allowed", "This server does not open a server-to-client stream"))

    @PostMapping("/api/v1/alerts")
    suspend fun ingest(
        @RequestBody(required = false) body: String?,
        @AuthenticationPrincipal jwt: Jwt?,
    ): ResponseEntity<String> {
        val res = alerts.ingest(callers.of(jwt), decode<AlertSignalJson>(body).toDomain())
        return json(res.toJson(), if (res.created) HttpStatus.CREATED else HttpStatus.OK)
    }

    /** Prometheus Alertmanager webhook. The team comes from ?team= or the "team" label. */
    @PostMapping("/api/v1/integrations/alertmanager")
    suspend fun alertmanager(
        @RequestBody(required = false) body: String?,
        @RequestParam(required = false) team: String?,
        @AuthenticationPrincipal jwt: Jwt?,
    ): ResponseEntity<String> {
        val p = callers.of(jwt)
        val root = runCatching { JSON.parseToJsonElement(body.orEmpty()).jsonObject }.getOrElse { throw Invalid("Invalid JSON") }
        val batch = (root["alerts"] as? JsonArray).orEmpty()
        if (batch.size > MAX_BATCH) throw org.springframework.web.server.ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "At most $MAX_BATCH alerts in one request")
        var created = 0; var updated = 0
        val errors = ArrayList<BatchError>()
        var first: DomainException? = null
        batch.forEachIndexed { i, el ->
            try {
                val res = alerts.ingest(p, alertmanagerSignal(el, team))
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

    private fun alertmanagerSignal(el: JsonElement, team: String?): AlertSignal {
        val a = el as? JsonObject ?: throw Invalid("Each alert must be a JSON object")
        fun strings(key: String) = (a[key] as? JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.content.orEmpty() } ?: emptyMap()
        val labels = strings("labels")
        val ann = strings("annotations")
        return AlertSignal(
            title = ann["summary"] ?: labels["alertname"] ?: "Alert",
            severity = severityOf(labels["severity"]),
            team = team ?: labels["team"] ?: throw Invalid("Set the 'team' label or the ?team= parameter"),
            source = "alertmanager",
            fingerprint = (a["fingerprint"] as? JsonPrimitive)?.content,
            status = if ((a["status"] as? JsonPrimitive)?.content == "resolved") AlertStatus.RESOLVED else AlertStatus.FIRING,
            description = ann["description"].orEmpty(),
            labels = labels,
            externalUrl = (a["generatorURL"] as? JsonPrimitive)?.content,
        )
    }

    private fun severityOf(s: String?): Severity = when (s?.lowercase()) {
        "critical", "page", "p1", "sev1", "fatal" -> Severity.SEV1
        "high", "error", "major", "p2", "sev2" -> Severity.SEV2
        "warning", "warn", "medium", "p3", "sev3" -> Severity.SEV3
        "low", "minor", "p4", "sev4" -> Severity.SEV4
        "info", "informational", "p5", "sev5" -> Severity.SEV5
        else -> Severity.SEV3
    }
}

/** Every HTTP error has the body {"error": code, "message": text}. */
@RestControllerAdvice
class HttpErrors {
    private val log = Logger.getLogger("mayday.http")

    @ExceptionHandler(DomainException::class)
    fun domain(e: DomainException, exchange: ServerWebExchange): ResponseEntity<String> {
        exchange.attributes[AuditFilter.REASON] = e.code
        val r = ResponseEntity.status(statusOf(e.code)).contentType(MediaType.APPLICATION_JSON)
        // Overload is temporary: monitoring tools retry the alert instead of dropping it.
        if (e.code == "unavailable" || e.code == "resource_exhausted") r.header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
        return r.body(errorBody(e.code, e.message ?: e.code))
    }

    @ExceptionHandler(org.springframework.web.server.ServerWebInputException::class)
    fun input(e: org.springframework.web.server.ServerWebInputException): ResponseEntity<String> = ResponseEntity.badRequest()
        .contentType(MediaType.APPLICATION_JSON).body(errorBody("invalid", e.reason ?: "Invalid request"))

    @ExceptionHandler(org.springframework.web.server.UnsupportedMediaTypeStatusException::class)
    fun mediaType(e: org.springframework.web.server.UnsupportedMediaTypeStatusException): ResponseEntity<String> =
        ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).contentType(MediaType.APPLICATION_JSON).body(errorBody("invalid", "Unsupported content type"))

    @ExceptionHandler(org.springframework.web.server.ResponseStatusException::class)
    fun status(e: org.springframework.web.server.ResponseStatusException): ResponseEntity<String> {
        val code = codeOf(e.statusCode.value())
        return ResponseEntity.status(e.statusCode).contentType(MediaType.APPLICATION_JSON).body(errorBody(code, e.reason ?: code))
    }

    @ExceptionHandler(Exception::class)
    fun other(e: Exception): ResponseEntity<String> {
        log.log(Level.SEVERE, "Request failed", e)
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
            .body(errorBody("internal", "Something went wrong. The error is logged."))
    }

    companion object {
        const val RETRY_AFTER_SECONDS = "2"

        fun codeOf(status: Int) = when (status) {
            404 -> "not_found"
            405 -> "method_not_allowed"
            401 -> "unauthenticated"
            403 -> "forbidden"
            503 -> "unavailable"
            429 -> "resource_exhausted"
            in 400..499 -> "invalid"
            else -> "internal"
        }

        fun statusOf(code: String) = when (code) {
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
