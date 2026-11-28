package mayday.contract

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.Demo
import mayday.eventually
import mayday.simulator.AlertSink
import mayday.simulator.Delivery
import mayday.simulator.HttpIntake
import mayday.simulator.LoadRunner
import mayday.simulator.LoadSettings
import mayday.simulator.ScenarioRunner
import mayday.simulator.Shop
import mayday.simulator.Signal
import mayday.simulator.Simulator
import mayday.simulator.SimulatorConfig
import org.junit.jupiter.api.AfterEach
import org.springframework.test.context.TestPropertySource
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The demo simulator: shop metrics follow the faults, scenarios fire and resolve alerts, and the control page drives both. */
class SimulatorContractTest {
    private class RecordingSink : AlertSink {
        val sent = CopyOnWriteArrayList<Signal>()
        override fun send(signal: Signal): Delivery { sent += signal; return Delivery(201, "a${sent.size}", created = true) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closers = ArrayList<AutoCloseable>()

    @AfterEach
    fun close() { closers.forEach { it.close() }; scope.cancel() }

    private fun runner(sink: AlertSink, shop: Shop = Shop(Random(1)), speed: Double = 2000.0) = ScenarioRunner(scope, shop, sink, speed, rnd = Random(1))

    @Test
    fun `shop metrics follow the faults in Prometheus format`() {
        val shop = Shop(Random(7))
        repeat(60) { shop.tick() }
        shop.service("payments-gateway").errorRatio = 0.5
        shop.service("checkout-api").latencyMs = 2000.0
        repeat(60) { shop.tick() }
        val text = shop.exposition()
        fun value(series: String) = text.lines().single { it.startsWith(series) }.substringAfterLast(' ').toDouble()
        val ok = value("""acme_http_requests_total{app="acme-shop",service="payments-gateway",team="billing",code="200"}""")
        val failed = value("""acme_http_requests_total{app="acme-shop",service="payments-gateway",team="billing",code="500"}""")
        assertTrue(failed / (ok + failed) in 0.2..0.3, "half of the second minute fails: ${failed / (ok + failed)}")
        val slow = value("""acme_http_request_duration_seconds_count{app="acme-shop",service="checkout-api"}""") -
            value("""acme_http_request_duration_seconds_bucket{app="acme-shop",service="checkout-api",le="1.0"}""")
        assertTrue(slow > 0, "requests above 1 s are counted")
        assertTrue(text.contains("acme_queue_depth{") && text.contains("acme_login_failures_total{"))
        shop.reset()
        assertEquals(Shop.BASE_ERRORS, shop.service("payments-gateway").errorRatio)
    }

    @Test
    fun `a scenario fires alerts and resolves them when it stops, and clears only its own faults`() = runBlocking {
        val sink = RecordingSink()
        val shop = Shop(Random(1))
        val r = runner(sink, shop)
        assertTrue(r.start("checkout-latency"))
        assertTrue(r.start("payment-provider-outage"))
        eventually { sink.sent.count { it.source == "sentry" } >= 1 && sink.sent.count { it.source == "cloudwatch" } >= 1 }
        assertEquals(0.35, shop.service("payments-gateway").errorRatio)
        val sentry = sink.sent.first { it.source == "sentry" }
        assertEquals("SEV1", sentry.severity); assertEquals("billing", sentry.team); assertEquals("FIRING", sentry.status)
        assertEquals("acme-shop", sentry.labels["app"])

        r.stop("payment-provider-outage")
        val resolved = sink.sent.filter { it.status == "RESOLVED" }.map { it.fingerprint }.toSet()
        assertEquals(sink.sent.filter { it.status == "FIRING" }.map { it.fingerprint }.toSet(), resolved, "every fired alert resolves")
        assertEquals(Shop.BASE_ERRORS, shop.service("payments-gateway").errorRatio)
        assertEquals(2000.0, shop.service("checkout-api").latencyMs, "the faults of the other scenario stay")
        assertNull(r.startedAt("payment-provider-outage"))
        r.stopAll()
        assertEquals(Shop.BASE_LATENCY_MS, shop.service("checkout-api").latencyMs)
    }

    @Test
    fun `a flapping alert fires again with the same fingerprint after it resolved`() = runBlocking {
        val sink = RecordingSink()
        val r = runner(sink)
        r.start("flapping-disk")
        eventually { sink.sent.size >= 3 }
        r.stop("flapping-disk")
        val first = sink.sent.take(3)
        assertEquals(listOf("FIRING", "RESOLVED", "FIRING"), first.map { it.status })
        assertEquals(1, first.map { it.fingerprint }.toSet().size)
    }

    @Test
    fun `a scenario stops by itself after its minutes`() = runBlocking {
        val sink = RecordingSink()
        val r = runner(sink, speed = 50_000.0)
        r.start("suspicious-logins")
        eventually { r.startedAt("suspicious-logins") == null }
        assertTrue(r.log.any { it.text.startsWith("stopped") })
    }

    @Test
    fun `LoadGen progress lines are read and the demo load reads only by default`() {
        val s = LoadRunner.parse("t=  30s users= 1000 streams=  990 inflight=   3 rps=   412 err=    2 p50=    3.1ms p95=   12.5ms p99=   40.0ms max=   90.0ms heap=120MB")
        assertNotNull(s)
        assertEquals(1000, s.users); assertEquals(412, s.rps); assertEquals(2, s.errors); assertEquals(12.5, s.p95)
        assertEquals(12.5, LoadRunner.parse("t=  30s users= 1000 streams=  990 inflight=   3 rps=   412 err=    2 p50=    3,1ms p95=   12,5ms p99=   40,0ms")!!.p95)
        assertNull(LoadRunner.parse("burst: 200 alerts in 10 s"))
        val cmd = LoadRunner("http://mayday:8080", "http://mayday:9091/metrics", "/opt/mayday/load", null, java = "java").command(LoadSettings(500, 30, 120))
        assertEquals(listOf("java"), cmd.take(1))
        assertTrue(cmd.containsAll(listOf("LoadGen", "--base", "http://mayday:8080", "--users", "500", "--run-id", "demo", "--write-prob", "0", "--alerts-per-min", "0", "--metrics")))
    }

    @Test
    fun `the control page starts and stops scenarios and refuses demo load while a benchmark runs`() {
        val benchmark = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/readyz") { it.sendResponseHeaders(200, -1); it.close() }
            start()
        }
        closers += AutoCloseable { benchmark.stop(0) }
        val config = SimulatorConfig(port = 0, benchmarkProbe = "http://127.0.0.1:${benchmark.address.port}/readyz")
        val sim = Simulator(config, sink = RecordingSink(), speed = 1.0).start()
        closers += sim
        val http = HttpClient.newHttpClient()
        val base = "http://127.0.0.1:${sim.port}"
        fun get(p: String) = http.send(HttpRequest.newBuilder(URI(base + p)).build(), HttpResponse.BodyHandlers.ofString())
        fun post(p: String, body: String = "") = http.send(HttpRequest.newBuilder(URI(base + p)).POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())

        assertTrue(get("/").body().contains("Acme Shop simulator"))
        assertTrue(get("/metrics").body().contains("acme_http_requests_total"))
        val scenarios = Json.parseToJsonElement(get("/api/state").body()).jsonObject["scenarios"]!!.jsonArray
        assertEquals(7, scenarios.size)
        assertTrue(scenarios.any { it.jsonObject["subject"]!!.jsonPrimitive.content == "self" })

        val started = post("/api/scenarios/invoice-backlog/start")
        assertEquals(200, started.statusCode())
        val sc = Json.parseToJsonElement(started.body()).jsonObject["scenarios"]!!.jsonArray.single { it.jsonObject["id"]!!.jsonPrimitive.content == "invoice-backlog" }
        assertNotNull(sc.jsonObject["startedAt"])
        assertEquals(404, post("/api/scenarios/nope/start").statusCode())
        assertEquals(200, post("/api/stop").statusCode())
        assertNull(sim.runner.startedAt("invoice-backlog"))

        val refused = post("/api/load/start", """{"users":10,"rampSeconds":1,"durationSeconds":10}""")
        assertEquals(409, refused.statusCode())
        assertTrue(refused.body().contains("make load"), refused.body())
        assertEquals(409, post("/api/load/start", """{"users":0}""").statusCode())
        assertTrue(!sim.load.running)
    }
}

/** The simulator sends through the real intake of Mayday with the demo alert token, so alerts, incidents and deduplication are real. */
@TestPropertySource(properties = ["spring.grpc.server.inprocess.name=simulator-contract"])
class SimulatorIntakeContractTest : ServerContract() {
    @Test
    fun `alerts of the simulator open incidents, deduplicate and resolve in Mayday`() = runBlocking {
        val token = "mdy_simulator_contract_token_0001"
        assertTrue(Demo.alertToken(app, token))
        val intake = HttpIntake(base, token)
        val signal = Signal("Checkout is slow", "SEV2", "checkout", "grafana", "sim-test-checkout", labels = mapOf("app" to "acme-shop"))
        val first = intake.send(signal)
        assertEquals(201, first.status, first.error)
        assertTrue(first.created && first.alertId.isNotEmpty())
        assertTrue(first.incidentKey.isNotEmpty(), "SEV2 opens an incident with the default team rules")
        val again = intake.send(signal)
        assertEquals(200, again.status)
        assertEquals(first.alertId, again.alertId)
        assertEquals(false, again.created)
        assertEquals(200, intake.send(signal.copy(status = "RESOLVED")).status)
        assertEquals(mayday.alerting.AlertStatus.RESOLVED, app.ports.alerts.get(first.alertId)!!.status)
        assertTrue(HttpIntake(base, "mdy_wrong_token_000000000000").send(signal).status == 401)
    }

    @Test
    fun `a flapping scenario reopens one alert in Mayday instead of making new ones`() = runBlocking {
        val token = "mdy_simulator_contract_token_0002"
        assertTrue(Demo.alertToken(app, token))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val sent = CopyOnWriteArrayList<Delivery>()
            val intake = HttpIntake(base, token)
            val r = ScenarioRunner(scope, Shop(Random(2)), { s -> intake.send(s).also { sent += it } }, 2000.0, rnd = Random(2))
            r.start("flapping-disk")
            eventually(timeoutMs = 15_000) { sent.size >= 3 }
            r.stop("flapping-disk")
            assertTrue(sent.all { it.error.isEmpty() }, sent.toString())
            assertEquals(1, sent.map { it.alertId }.filter { it.isNotEmpty() }.toSet().size, "one alert, reopened")
        } finally {
            scope.cancel()
        }
    }
}
