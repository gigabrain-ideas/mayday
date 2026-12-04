package acme.shop

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.DoubleAdder
import kotlin.random.Random

/**
 * The simulated "Acme Shop": a few services with request, error and latency metrics, a job queue and sign-in failures.
 * Scenarios change the fault values; [tick] turns them into counters, which Prometheus scrapes from `/metrics` like the metrics of
 * a real application. The shop's own Grafana rules ([GrafanaSetup], folder "Acme Shop") fire on them.
 */
class Shop(
    private val rnd: Random = Random.Default,
) {
    class Service(
        val name: String,
        val team: String,
        val rps: Double,
    ) {
        @Volatile var errorRatio = BASE_ERRORS

        @Volatile var latencyMs = BASE_LATENCY_MS
        val ok = AtomicLong()
        val errors = AtomicLong()
        val buckets = Array(BUCKETS.size) { AtomicLong() }
        val count = AtomicLong()
        val sum = DoubleAdder()

        fun reset() {
            errorRatio = BASE_ERRORS
            latencyMs = BASE_LATENCY_MS
        }
    }

    val services =
        listOf(
            Service("checkout-api", "checkout", 40.0),
            Service("cart", "checkout", 60.0),
            Service("search", "checkout", 80.0),
            Service("payments-gateway", "billing", 25.0),
            Service("billing-worker", "billing", 5.0),
            Service("identity", "identity", 30.0),
        )

    @Volatile var queueDepth = BASE_QUEUE

    @Volatile var loginFailuresPerSecond = BASE_LOGIN_FAILURES
    private val loginFailures = AtomicLong()

    fun service(name: String) = services.single { it.name == name }

    /** Adds the requests of [seconds] at the current fault values. */
    fun tick(seconds: Double = 1.0) {
        for (s in services) {
            val n = (s.rps * seconds * (0.9 + rnd.nextDouble() * 0.2)).toLong().coerceAtLeast(1)
            val failed = (n * s.errorRatio + rnd.nextDouble()).toLong().coerceAtMost(n)
            s.ok.addAndGet(n - failed)
            s.errors.addAndGet(failed)
            val seconds = s.latencyMs * (0.8 + rnd.nextDouble() * 0.4) / 1000
            BUCKETS.forEachIndexed { i, le -> if (seconds <= le) s.buckets[i].addAndGet(n) }
            s.count.addAndGet(n)
            s.sum.add(seconds * n)
        }
        loginFailures.addAndGet((loginFailuresPerSecond * seconds + rnd.nextDouble()).toLong())
    }

    fun reset() {
        services.forEach { it.reset() }
        queueDepth = BASE_QUEUE
        loginFailuresPerSecond = BASE_LOGIN_FAILURES
    }

    /** Prometheus text format. */
    fun exposition(): String =
        buildString {
            val app = "app=\"acme-shop\""
            appendLine("# TYPE acme_http_requests_total counter")
            for (s in services) {
                appendLine("acme_http_requests_total{$app,service=\"${s.name}\",team=\"${s.team}\",code=\"200\"} ${s.ok.get()}")
                appendLine("acme_http_requests_total{$app,service=\"${s.name}\",team=\"${s.team}\",code=\"500\"} ${s.errors.get()}")
            }
            appendLine("# TYPE acme_http_request_duration_seconds histogram")
            for (s in services) {
                BUCKETS.forEachIndexed {
                    i,
                    le,
                    ->
                    appendLine("acme_http_request_duration_seconds_bucket{$app,service=\"${s.name}\",le=\"$le\"} ${s.buckets[i].get()}")
                }
                appendLine("acme_http_request_duration_seconds_bucket{$app,service=\"${s.name}\",le=\"+Inf\"} ${s.count.get()}")
                appendLine("acme_http_request_duration_seconds_count{$app,service=\"${s.name}\"} ${s.count.get()}")
                appendLine("acme_http_request_duration_seconds_sum{$app,service=\"${s.name}\"} ${s.sum.sum()}")
            }
            appendLine("# TYPE acme_queue_depth gauge")
            appendLine("acme_queue_depth{$app,service=\"billing-worker\",queue=\"invoices\"} ${queueDepth.toLong()}")
            appendLine("# TYPE acme_login_failures_total counter")
            appendLine("acme_login_failures_total{$app,service=\"identity\"} ${loginFailures.get()}")
        }

    companion object {
        const val BASE_ERRORS = 0.002
        const val BASE_LATENCY_MS = 80.0
        const val BASE_QUEUE = 40.0
        const val BASE_LOGIN_FAILURES = 0.2
        val BUCKETS = listOf(0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0)
    }
}
