package acme.shop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.random.Random

/** How alerts of a scenario reach Mayday: Grafana rules on the shop's metrics (webhook), direct sends of other tools, or both. */
enum class Path { GRAFANA, DIRECT, BOTH }

/** "acme" scenarios break the shop; "self" scenarios also make Mayday's own Grafana rules fire on Mayday. */
enum class Subject { ACME, SELF }

class Scenario(
    val id: String,
    val title: String,
    val description: String,
    val path: Path,
    val subject: Subject,
    val minutes: Int,
    val run: suspend ScenarioContext.() -> Unit,
)

data class LogEntry(
    val at: Instant,
    val scenario: String,
    val text: String,
    val alertId: String = "",
    val incidentKey: String = "",
    val error: Boolean = false,
)

/** What a running scenario can do. Every wait goes through [sleep], so tests run scenarios faster with a higher speed. */
class ScenarioContext(
    val scenario: Scenario,
    val shop: Shop,
    private val sink: AlertSink,
    private val log: (LogEntry) -> Unit,
    private val speed: Double,
    private val traceLink: (String) -> String?,
    val rnd: Random,
) {
    /** Fingerprints of firing alerts, resolved when the scenario ends. */
    internal val firing = ConcurrentHashMap<String, Signal>()
    private val undo = ConcurrentLinkedDeque<() -> Unit>()

    /** Fault helpers: each remembers how to undo itself, so stopping one scenario leaves the faults of another in place. */
    fun latency(
        service: String,
        ms: Double,
    ) = shop.service(service).let { s ->
        undo.push { s.latencyMs = Shop.BASE_LATENCY_MS }
        s.latencyMs =
            ms
    }

    fun errors(
        service: String,
        ratio: Double,
    ) = shop.service(service).let { s ->
        undo.push { s.errorRatio = Shop.BASE_ERRORS }
        s.errorRatio =
            ratio
    }

    fun queue(depth: Double) {
        undo.push { shop.queueDepth = Shop.BASE_QUEUE }
        shop.queueDepth = depth
    }

    fun loginFailures(perSecond: Double) {
        undo.push { shop.loginFailuresPerSecond = Shop.BASE_LOGIN_FAILURES }
        shop.loginFailuresPerSecond =
            perSecond
    }

    internal fun clearFaults() {
        while (true) (undo.pollFirst() ?: break).invoke()
    }

    suspend fun sleep(seconds: Double) = delay((seconds * 1000 / speed).toLong().coerceAtLeast(1))

    fun note(text: String) = log(LogEntry(Instant.now(), scenario.id, text))

    /** Sends a firing alert (again: Mayday deduplicates it by fingerprint). The latest failing trace of [service] becomes its link. */
    fun fire(
        title: String,
        severity: String,
        team: String,
        source: String,
        service: String,
        rule: String,
        description: String = "",
    ) {
        val s =
            Signal(
                title,
                severity,
                team,
                source,
                "acme-${scenario.id}-$rule-$service",
                description = description,
                labels = mapOf("app" to "acme-shop", "service" to service, "alertname" to rule, "scenario" to scenario.id),
                externalUrl = traceLink(service),
            )
        firing[s.fingerprint] = s
        deliver(s, "fired $title ($severity, $source → team $team)")
    }

    fun resolve(fingerprintPart: String? = null) {
        for ((fp, s) in firing.entries.toList()) {
            if (fingerprintPart != null && !fp.contains(fingerprintPart)) continue
            firing.remove(fp)
            deliver(s.copy(status = "RESOLVED"), "resolved ${s.title}")
        }
    }

    private fun deliver(
        s: Signal,
        text: String,
    ) {
        val d = sink.send(s)
        val outcome =
            when {
                d.error.isNotEmpty() -> " failed: HTTP ${d.status} ${d.error}"
                s.status == "RESOLVED" -> ""
                d.created -> " — new alert" + (if (d.incidentKey.isNotEmpty()) ", incident ${d.incidentKey}" else "")
                else -> " — deduplicated"
            }
        log(LogEntry(Instant.now(), scenario.id, text + outcome, d.alertId, d.incidentKey, d.error.isNotEmpty()))
    }
}

/** Starts and stops scenarios. A scenario stops by itself after its minutes; stopping resolves its alerts and clears its faults. */
class ScenarioRunner(
    private val scope: CoroutineScope,
    private val shop: Shop,
    private val sink: AlertSink,
    private val speed: Double = 1.0,
    private val traceLink: (String) -> String? = { null },
    private val rnd: Random = Random.Default,
    val scenarios: List<Scenario> = Scenarios.all,
) {
    private val running = ConcurrentHashMap<String, Pair<Job, Instant>>()
    val log = ConcurrentLinkedDeque<LogEntry>()

    private fun add(e: LogEntry) {
        log.addFirst(e)
        while (log.size > 300) log.pollLast()
    }

    fun startedAt(id: String): Instant? = running[id]?.second

    fun start(id: String): Boolean {
        val sc = scenarios.firstOrNull { it.id == id } ?: return false
        if (running.containsKey(id)) return true
        val ctx = ScenarioContext(sc, shop, sink, ::add, speed, traceLink, rnd)
        val job =
            scope.launch {
                add(LogEntry(Instant.now(), id, "started: ${sc.title}"))
                try {
                    withTimeoutOrNull((sc.minutes * 60_000 / speed).toLong()) { sc.run(ctx) }
                } finally {
                    withContext(NonCancellable) {
                        ctx.resolve()
                        ctx.clearFaults()
                        running.remove(id)
                        add(LogEntry(Instant.now(), id, "stopped: ${sc.title}"))
                    }
                }
            }
        running[id] = job to Instant.now()
        return true
    }

    suspend fun stop(id: String): Boolean {
        val (job, _) = running[id] ?: return scenarios.any { it.id == id }
        job.cancel()
        job.join()
        return true
    }

    suspend fun stopAll() = running.keys.toList().forEach { stop(it) }
}

object Scenarios {
    private suspend fun ScenarioContext.hold() {
        while (kotlin.coroutines.coroutineContext.isActive) sleep(5.0)
    }

    val all =
        listOf(
            Scenario(
                "checkout-latency",
                "Checkout is slow",
                "checkout-api answers in about 2 s. The Grafana rule AcmeCheckoutLatencyHigh fires after about 2 minutes (SEV2, team Checkout) and opens an incident.",
                Path.GRAFANA,
                Subject.ACME,
                10,
            ) {
                latency("checkout-api", 2000.0)
                note("checkout-api latency set to 2 s; Grafana fires after its rule waits 1 minute")
                hold()
            },
            Scenario(
                "payment-provider-outage",
                "Payment provider outage",
                "payments-gateway fails 35 % of charges. Grafana fires AcmePaymentErrors (SEV1, Billing); Sentry and CloudWatch send their own alerts at once, and repeat them every 30 s.",
                Path.BOTH,
                Subject.ACME,
                8,
            ) {
                errors("payments-gateway", 0.35)
                errors("checkout-api", 0.08)
                note("payments-gateway errors at 35 %, checkout-api at 8 %")
                sleep(5.0)
                while (true) {
                    fire(
                        "PaymentProviderTimeout in payments-gateway",
                        "SEV1",
                        "billing",
                        "sentry",
                        "payments-gateway",
                        "PaymentProviderTimeout",
                        "TimeoutError: card processor did not answer in 10 s",
                    )
                    fire("ALB 5XX above 5 % on checkout-alb", "SEV2", "checkout", "cloudwatch", "checkout-api", "ALB5XX")
                    sleep(30.0)
                }
            },
            Scenario(
                "invoice-backlog",
                "Invoice queue backlog",
                "The invoice queue grows to 3,000 jobs. Grafana fires AcmeQueueBacklog (SEV3, Billing): an alert, but no incident.",
                Path.GRAFANA,
                Subject.ACME,
                10,
            ) {
                while (true) {
                    queue((shop.queueDepth * 1.6).coerceAtMost(3000.0))
                    sleep(10.0)
                }
            },
            Scenario(
                "suspicious-logins",
                "Suspicious sign-ins",
                "Failed sign-ins go to 25 per second. The SIEM sends SuspiciousLoginBurst (SEV2, Identity) and Grafana fires AcmeLoginFailures.",
                Path.BOTH,
                Subject.ACME,
                8,
            ) {
                loginFailures(25.0)
                sleep(8.0)
                fire(
                    "SuspiciousLoginBurst: 1,800 failed sign-ins from 3 networks",
                    "SEV2",
                    "identity",
                    "siem",
                    "identity",
                    "SuspiciousLoginBurst",
                    "Failed sign-ins for many accounts from AS64500, AS64501 and AS64502 in 2 minutes.",
                )
                hold()
            },
            Scenario(
                "flapping-disk",
                "Flapping disk alert",
                "Kafka broker 3 crosses 80 % disk, recovers and crosses again. One alert reopens instead of a new one each time (deduplication).",
                Path.DIRECT,
                Subject.ACME,
                6,
            ) {
                while (true) {
                    fire("KafkaDiskUsageHigh: broker-3 disk above 80 %", "SEV3", "sre", "prometheus", "kafka", "KafkaDiskUsageHigh")
                    sleep(45.0)
                    resolve("KafkaDiskUsageHigh")
                    sleep(30.0)
                }
            },
            Scenario(
                "noisy-low-sev",
                "Low-severity noise",
                "Every 15 s one of a few SEV4 and SEV5 alerts fires again. Shows how Mayday counts repeats instead of making new alerts.",
                Path.DIRECT,
                Subject.ACME,
                6,
            ) {
                val noise =
                    listOf(
                        listOf("Search index lag above 2 min", "SEV4", "checkout", "search", "SearchIndexLag"),
                        listOf("Cart cache hit ratio below 90 %", "SEV5", "checkout", "cart", "CartCacheHitRatio"),
                        listOf("Token refresh retries above normal", "SEV4", "identity", "identity", "TokenRefreshRetries"),
                        listOf("Invoice PDF render slower than usual", "SEV5", "billing", "billing-worker", "InvoiceRenderSlow"),
                    )
                while (true) {
                    val n = noise[rnd.nextInt(noise.size)]
                    fire(n[0], n[1], n[2], "datadog", n[3], n[4])
                    sleep(15.0)
                }
            },
            Scenario(
                "alert-storm",
                "Alert storm",
                "400 alerts in 60 s from many services of the shop, as in a large outage. Mayday's own Grafana rule AlertIntakeStorm then fires on Mayday's intake rate (SEV3, SRE): Mayday monitors Mayday.",
                Path.DIRECT,
                Subject.SELF,
                6,
            ) {
                val services = shop.services.map { it.name } + listOf("edge-lb", "kafka", "postgres-primary", "redis")
                repeat(400) { i ->
                    val svc = services[i % services.size]
                    fire(
                        "Health check failing on $svc (${i % 60})",
                        if (i % 25 ==
                            0
                        ) {
                            "SEV2"
                        } else {
                            "SEV4"
                        },
                        listOf("sre", "checkout", "billing", "identity")[i % 4],
                        "prometheus",
                        svc,
                        "HealthCheckFailing${i % 60}",
                    )
                    sleep(0.15)
                }
                note("storm sent; the alerts stay firing until the scenario stops")
                hold()
            },
        )
}
