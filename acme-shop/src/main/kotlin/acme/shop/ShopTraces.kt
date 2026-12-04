package acme.shop

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Request traces of the shop as OTLP/JSON, so Tempo shows the shop's services next to Mayday and an alert can link to a
 * failing request. A trace is a SERVER span of the entry service and a CLIENT + SERVER pair for the service it calls.
 * Errors and durations follow the fault values of [shop].
 */
class ShopTraces(
    private val shop: Shop,
    private val endpoint: String?,
    private val http: HttpClient = HttpClient.newHttpClient(),
    private val rnd: Random = Random.Default,
) {
    /** The trace id of the latest failing request of each service. */
    val lastError = ConcurrentHashMap<String, String>()

    private data class Span(
        val service: String,
        val traceId: String,
        val spanId: String,
        val parent: String?,
        val name: String,
        val kind: Int,
        val start: Long,
        val end: Long,
        val error: Boolean,
        val attrs: Map<String, String>,
    )

    private val flows =
        listOf(
            Triple("checkout-api", "POST /checkout", "payments-gateway" to "POST /charge"),
            Triple("cart", "GET /cart", "search" to "GET /search"),
            Triple("identity", "POST /login", null),
            Triple("billing-worker", "invoice.render", "payments-gateway" to "POST /refund"),
        )

    private fun hex(bytes: Int) = buildString { repeat(bytes) { append("%02x".format(rnd.nextInt(256))) } }

    /** One trace per flow. Returns the number of spans sent (0 without an endpoint). */
    fun emit(nowNanos: Long = System.currentTimeMillis() * 1_000_000): Int {
        if (endpoint.isNullOrBlank()) return 0
        val spans = ArrayList<Span>()
        for ((entry, name, call) in flows) {
            val e = shop.service(entry)
            val trace = hex(16)
            val root = hex(8)
            val callee = call?.let { shop.service(it.first) }
            val calleeMs = callee?.let { it.latencyMs * (0.8 + rnd.nextDouble() * 0.4) } ?: 0.0
            val totalMs = e.latencyMs * (0.8 + rnd.nextDouble() * 0.4) + calleeMs
            val calleeFailed = callee != null && rnd.nextDouble() < callee.errorRatio
            val failed = calleeFailed || rnd.nextDouble() < e.errorRatio
            val end = nowNanos
            val start = end - (totalMs * 1_000_000).toLong()
            spans +=
                Span(
                    entry,
                    trace,
                    root,
                    null,
                    name,
                    2,
                    start,
                    end,
                    failed,
                    mapOf(
                        "http.route" to name.substringAfter(' '),
                        "app" to "acme-shop",
                    ),
                )
            if (callee != null) {
                val client = hex(8)
                val cs = start + ((totalMs - calleeMs) / 2 * 1_000_000).toLong()
                val ce = cs + (calleeMs * 1_000_000).toLong()
                spans +=
                    Span(entry, trace, client, root, "call ${callee.name}", 3, cs, ce, calleeFailed, mapOf("server.address" to callee.name))
                spans +=
                    Span(
                        callee.name,
                        trace,
                        hex(8),
                        client,
                        call.second,
                        2,
                        cs,
                        ce,
                        calleeFailed,
                        mapOf("http.route" to call.second.substringAfter(' '), "app" to "acme-shop"),
                    )
                if (calleeFailed) lastError[callee.name] = trace
            }
            if (failed) lastError[entry] = trace
        }
        send(spans)
        return spans.size
    }

    private fun send(spans: List<Span>) {
        val body =
            buildString {
                append("{\"resourceSpans\":[")
                spans.groupBy { it.service }.entries.forEachIndexed { i, (service, list) ->
                    if (i > 0) append(',')
                    append("{\"resource\":{\"attributes\":[{\"key\":\"service.name\",\"value\":{\"stringValue\":\"").append(service)
                    append(
                        "\"}},{\"key\":\"service.namespace\",\"value\":{\"stringValue\":\"acme-shop\"}}]},\"scopeSpans\":[{\"scope\":{\"name\":\"acme-shop\"},\"spans\":[",
                    )
                    list.forEachIndexed { j, s ->
                        if (j > 0) append(',')
                        append("{\"traceId\":\"${s.traceId}\",\"spanId\":\"${s.spanId}\",")
                        if (s.parent != null) append("\"parentSpanId\":\"${s.parent}\",")
                        append(
                            "\"name\":\"${s.name}\",\"kind\":${s.kind},\"startTimeUnixNano\":\"${s.start}\",\"endTimeUnixNano\":\"${s.end}\",",
                        )
                        append("\"attributes\":[")
                        append(s.attrs.entries.joinToString(",") { (k, v) -> "{\"key\":\"$k\",\"value\":{\"stringValue\":\"$v\"}}" })
                        append("],\"status\":{\"code\":${if (s.error) 2 else 0}}}")
                    }
                    append("]}]}")
                }
                append("]}")
            }
        runCatching {
            http.send(
                HttpRequest
                    .newBuilder(URI.create(endpoint!!.trimEnd('/') + "/v1/traces"))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build(),
                HttpResponse.BodyHandlers.discarding(),
            )
        }
    }
}
