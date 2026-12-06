package mayday.agents.infrastructure.dispatch

import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.RunDispatch
import mayday.agents.domain.secondary.AgentDispatcher
import mayday.shared.domain.secondary.SpanKind
import mayday.shared.domain.secondary.SpanScope
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.domain.services.Crypto
import mayday.shared.infrastructure.json.JSON
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Push delivery. The body is signed: X-Mayday-Signature = sha256=HMAC(secret, timestamp + "." + body).
 * Receivers must check the timestamp to block replays. The W3C traceparent header links the receiver's trace to the run.
 */
class WebhookDispatcher(
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
    private val telemetry: Telemetry = Telemetry.noop,
) : AgentDispatcher {
    override suspend fun dispatch(
        agent: Agent,
        secret: String,
        dispatch: RunDispatch,
    ) {
        val payload = dispatch.toPayload()
        val url = agent.endpointUrl ?: throw IllegalStateException("The agent has no endpoint URL")
        val uri = URI(url)
        val attrs =
            mapOf(
                "http.request.method" to "POST",
                "server.address" to uri.host,
                "server.port" to uri.port.takeIf { it > 0 },
                "mayday.agent.id" to agent.id,
                "mayday.run.id" to payload.run.id,
            )
        telemetry.span("POST webhook", attrs, SpanKind.CLIENT) { span -> send(uri, secret, payload, span) }
    }

    private suspend fun send(
        uri: URI,
        secret: String,
        payload: WebhookPayload,
        span: SpanScope,
    ) {
        val trace = telemetry.propagationHeaders()
        val body = JSON.encodeToString(WebhookPayload.serializer(), payload)
        val ts = (System.currentTimeMillis() / 1000).toString()
        val sig = Crypto.hmacHex(secret, "$ts.$body")
        var last: Exception? = null
        for (attempt in 0 until 3) {
            span.set("http.request.resend_count", attempt.takeIf { it > 0 })
            try {
                val req =
                    HttpRequest
                        .newBuilder(uri)
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json")
                        .header("User-Agent", "Mayday-Webhook/1")
                        .header("X-Mayday-Event", payload.event)
                        .header("X-Mayday-Delivery", payload.run.id.toString())
                        .header("X-Mayday-Timestamp", ts)
                        .header("X-Mayday-Signature", "sha256=$sig")
                        .apply { trace.forEach { (k, v) -> header(k, v) } }
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build()
                val resp = http.sendAsync(req, HttpResponse.BodyHandlers.discarding()).await()
                span.set("http.response.status_code", resp.statusCode())
                if (resp.statusCode() in 200..299) return
                if (resp.statusCode() in 400..499 &&
                    resp.statusCode() != 429
                ) {
                    throw IllegalStateException("Endpoint answered HTTP ${resp.statusCode()}")
                }
                last = IllegalStateException("Endpoint answered HTTP ${resp.statusCode()}")
            } catch (e: IllegalStateException) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
            delay(500L shl attempt)
        }
        throw last ?: IllegalStateException("Delivery failed")
    }
}
