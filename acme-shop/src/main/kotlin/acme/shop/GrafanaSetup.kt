package acme.shop

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Deploys the shop's own Grafana content through the Grafana HTTP API: the folder "Acme Shop", its alert rule group and its
 * dashboard. Every call is an upsert with fixed uids, so each start of the shop deploys again without duplicates.
 * Alerts reach Mayday through the notification policy of the Grafana it deploys to (each rule has a `team` label).
 * [prometheusUid] is the data source of the shop's metrics (`mimir` in the local stack), [tempoUid] the trace data source.
 */
class GrafanaSetup(
    private val base: String,
    private val token: String? = null,
    private val prometheusUid: String = "mimir",
    private val tempoUid: String = "tempo",
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
) {
    class Rule(
        val uid: String,
        val title: String,
        val expr: String,
        val op: String,
        val threshold: Double,
        val severity: String,
        val team: String,
        val summary: String,
        val description: String,
    )

    /** The shop's rules on its own metrics (Shop.exposition). */
    val rules =
        listOf(
            Rule(
                "acme-checkout-latency",
                "AcmeCheckoutLatencyHigh",
                """histogram_quantile(0.95, sum by (le) (rate(acme_http_request_duration_seconds_bucket{service="checkout-api"}[1m])))""",
                "gt",
                1.0,
                "high",
                "checkout",
                "Checkout is slow",
                """p95 latency of checkout-api is {{ ${'$'}values.A.Value | printf "%.2f" }} s.""",
            ),
            Rule(
                "acme-payment-errors",
                "AcmePaymentErrors",
                """sum(rate(acme_http_requests_total{service="payments-gateway", code="500"}[1m])) / clamp_min(sum(rate(acme_http_requests_total{service="payments-gateway"}[1m])), 1e-9)""",
                "gt",
                0.1,
                "critical",
                "billing",
                "Payments fail",
                """{{ ${'$'}values.A.Value | humanizePercentage }} of charges in payments-gateway fail.""",
            ),
            Rule(
                "acme-queue-backlog",
                "AcmeQueueBacklog",
                """max(acme_queue_depth{queue="invoices"})""",
                "gt",
                1000.0,
                "warning",
                "billing",
                "Invoice queue backlog",
                """{{ ${'$'}values.A.Value }} invoice jobs wait.""",
            ),
            Rule(
                "acme-login-failures",
                "AcmeLoginFailures",
                """sum(rate(acme_login_failures_total{service="identity"}[1m]))""",
                "gt",
                5.0,
                "high",
                "identity",
                "Many failed sign-ins",
                """{{ ${'$'}values.A.Value | printf "%.1f" }} failed sign-ins per second.""",
            ),
        )

    private fun request(path: String) =
        HttpRequest
            .newBuilder(URI.create(base.trimEnd('/') + path))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .also { b -> token?.let { b.header("Authorization", "Bearer $it") } }

    private fun send(
        method: String,
        path: String,
        body: JsonObject?,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> {
        val b = request(path)
        headers.forEach { (k, v) -> b.header(k, v) }
        b.method(method, body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) } ?: HttpRequest.BodyPublishers.noBody())
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun check(
        r: HttpResponse<String>,
        what: String,
        vararg ok: Int,
    ) {
        if (r.statusCode() !in 200..299 &&
            r.statusCode() !in ok
        ) {
            throw IllegalStateException("$what: HTTP ${r.statusCode()} ${r.body().take(300)}")
        }
    }

    fun ruleGroup(): JsonObject =
        buildJsonObject {
            put("title", GROUP)
            put("interval", 30)
            putJsonArray("rules") {
                for (r in rules) {
                    addJsonObject {
                        put("uid", r.uid)
                        put("title", r.title)
                        put("folderUID", FOLDER_UID)
                        put("ruleGroup", GROUP)
                        put("orgID", 1)
                        put("condition", "C")
                        put("for", "1m")
                        put("noDataState", "OK")
                        put("execErrState", "Error")
                        putJsonArray("data") {
                            addJsonObject {
                                put("refId", "A")
                                put("datasourceUid", prometheusUid)
                                putJsonObject("relativeTimeRange") {
                                    put("from", 600)
                                    put("to", 0)
                                }
                                putJsonObject("model") {
                                    put("refId", "A")
                                    put("expr", r.expr)
                                    put("instant", true)
                                }
                            }
                            addJsonObject {
                                put("refId", "C")
                                put("datasourceUid", "__expr__")
                                putJsonObject("relativeTimeRange") {
                                    put("from", 0)
                                    put("to", 0)
                                }
                                putJsonObject("model") {
                                    put("refId", "C")
                                    put("type", "threshold")
                                    put("expression", "A")
                                    putJsonArray("conditions") {
                                        addJsonObject {
                                            putJsonObject("evaluator") {
                                                put("type", r.op)
                                                putJsonArray("params") { add(r.threshold) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        putJsonObject("labels") {
                            put("severity", r.severity)
                            put("team", r.team)
                            put("app", "acme-shop")
                        }
                        putJsonObject("annotations") {
                            put("summary", r.summary)
                            put("description", r.description)
                        }
                    }
                }
            }
        }

    fun dashboard(): JsonObject =
        buildJsonObject {
            val text =
                GrafanaSetup::class.java
                    .getResource("/acme/dashboard.json")!!
                    .readText()
                    .replace("\${prometheus}", prometheusUid)
                    .replace("\${tempo}", tempoUid)
            put(
                "dashboard",
                kotlinx.serialization.json.Json
                    .parseToJsonElement(text),
            )
            put("folderUid", FOLDER_UID)
            put("overwrite", true)
            put("message", "Deployed by acme-shop")
        }

    /** Folder, rule group and dashboard. Throws with the HTTP status when Grafana refuses a call. */
    fun deploy() {
        val folder = send("GET", "/api/folders/$FOLDER_UID", null)
        if (folder.statusCode() ==
            404
        ) {
            check(
                send(
                    "POST",
                    "/api/folders",
                    buildJsonObject {
                        put("uid", FOLDER_UID)
                        put("title", FOLDER_TITLE)
                    },
                ),
                "create folder",
                409,
                412,
            )
        } else {
            check(folder, "read folder")
        }
        check(
            send("PUT", "/api/v1/provisioning/folder/$FOLDER_UID/rule-groups/$GROUP", ruleGroup(), mapOf("X-Disable-Provenance" to "true")),
            "rule group",
        )
        check(send("POST", "/api/dashboards/db", dashboard()), "dashboard")
    }

    /** Waits for Grafana (it may start after the shop) and deploys; gives up after [attempts]. */
    suspend fun deployWithRetry(
        attempts: Int = 60,
        pause: Duration = Duration.ofSeconds(5),
    ): Boolean {
        repeat(attempts) { i ->
            try {
                deploy()
                println("acme-shop: deployed the folder \"$FOLDER_TITLE\", ${rules.size} alert rules and the dashboard to Grafana")
                return true
            } catch (e: Exception) {
                if (i % 12 == 0 ||
                    i == attempts - 1
                ) {
                    System.err.println("acme-shop: Grafana setup attempt ${i + 1}/$attempts failed: ${e.message}")
                }
                delay(pause.toMillis())
            }
        }
        return false
    }

    companion object {
        const val FOLDER_UID = "acme-shop"
        const val FOLDER_TITLE = "Acme Shop"
        const val GROUP = "acme-shop"
    }
}
