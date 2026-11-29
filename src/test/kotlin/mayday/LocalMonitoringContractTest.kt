package mayday

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.adapters.telemetry.BrowserTraces
import mayday.alerting.domain.model.AlertFilter
import mayday.identity.domain.model.TokenScope
import mayday.shared.domain.model.Severity
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import org.springframework.beans.factory.annotation.Autowired
import mayday.adapters.demo.Demo
import mayday.infrastructure.telemetry.TelemetryConfiguration

/**
 * The local monitoring stack (compose.yaml): the web interface sends its spans through Mayday to the collector, and
 * Grafana alerting sends alerts to the Alertmanager intake with the demo alert token.
 */
@TestPropertySource(properties = ["spring.grpc.server.inprocess.name=local-monitoring-contract", "mayday.telemetry.browser=true"])
class LocalMonitoringContractTest : ServerContract() {
    @Autowired private lateinit var demo: Demo
    class Received(val path: String, val contentType: String?, val body: ByteArray)

    companion object {
        val received = CopyOnWriteArrayList<Received>()
        @Volatile var collectorStatus = 200
        private val collector: HttpServer by lazy {
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { ex ->
                    received += Received(ex.requestURI.path, ex.requestHeaders.getFirst("Content-Type"), ex.requestBody.readAllBytes())
                    ex.sendResponseHeaders(collectorStatus, -1); ex.close()
                }
                start()
            }
        }

        @JvmStatic
        @DynamicPropertySource
        fun endpoint(registry: DynamicPropertyRegistry) {
            registry.add("mayday.telemetry.endpoint") { "http://127.0.0.1:${collector.address.port}" }
        }
    }

    private val spans = """{"resourceSpans":[{"resource":{"attributes":[{"key":"service.name","value":{"stringValue":"mayday-web"}}]},"scopeSpans":[]}]}"""
    private fun relay(body: String?, headers: Map<String, String>, contentType: String = "application/json") =
        send("POST", BrowserTraces.PATH, body, headers, contentType)
    private fun browser(email: String) = mapOf("Cookie" to login(email), "X-Requested-With" to "mayday")

    @Test
    fun `a signed-in browser sends OTLP spans to the collector traces endpoint`() {
        received.clear(); collectorStatus = 200
        val r = relay(spans, browser("member@example.com"))
        assertEquals(202, r.statusCode(), r.body())
        val got = received.single()
        assertEquals("/v1/traces", got.path)
        assertEquals("application/json", got.contentType)
        assertContentEquals(spans.toByteArray(), got.body)
    }

    @Test
    fun `OTLP protobuf passes unchanged`() {
        received.clear(); collectorStatus = 200
        val bytes = byteArrayOf(0x0a, 0x00)
        val r = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI(base + BrowserTraces.PATH))
            .header("Content-Type", "application/x-protobuf").header("Cookie", login("member@example.com")).header("X-Requested-With", "mayday")
            .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(bytes)).build(), java.net.http.HttpResponse.BodyHandlers.ofString())
        assertEquals(202, r.statusCode(), r.body())
        assertContentEquals(bytes, received.single().body)
    }

    @Test
    fun `the relay refuses callers and payloads that it must not forward`() {
        received.clear(); collectorStatus = 200
        assertEquals(401, relay(spans, emptyMap()).statusCode())
        assertEquals(403, relay(spans, mapOf("Cookie" to login("member@example.com"))).statusCode(), "a cookie without X-Requested-With is a cross-site form")
        assertEquals(400, relay(spans, browser("member@example.com"), "text/plain").statusCode())
        assertEquals(413, relay("x".repeat(BrowserTraces.MAX_BYTES + 1), browser("member@example.com")).statusCode())
        assertTrue(received.isEmpty(), "nothing reaches the collector")
        assertEquals(202, relay("x".repeat(BrowserTraces.MAX_BYTES), browser("member@example.com")).statusCode(), "a full batch passes")
    }

    @Test
    fun `a collector failure is unavailable`() {
        received.clear(); collectorStatus = 500
        try {
            val r = relay(spans, browser("member@example.com"))
            assertEquals(503, r.statusCode(), r.body())
            assertEquals("unavailable", json(r).jsonObject["error"]!!.jsonPrimitive.content)
        } finally { collectorStatus = 200 }
    }

    @Test
    fun `probes, scrapes and the relay make no server spans`() {
        val quiet = TelemetryConfiguration().quietPaths()
        fun traced(path: String) = quiet.test("http.server.requests", org.springframework.http.server.reactive.observation.ServerRequestObservationContext(
            org.springframework.mock.http.server.reactive.MockServerHttpRequest.post(path).build(),
            org.springframework.mock.http.server.reactive.MockServerHttpResponse(), emptyMap()))
        for (p in listOf("/metrics", "/livez", "/readyz", "/healthz", BrowserTraces.PATH)) assertFalse(traced(p), p)
        for (p in listOf("/api/v1/alerts", "/mcp", "/mayday.v1.IncidentService/ListIncidents", "/metricsx")) assertTrue(traced(p), p)
    }

    @Test
    fun `the demo alert token sends a Grafana alert to the Alertmanager intake`() = runBlocking {
        val secret = "mdy_local_monitoring_contract_token"
        assertTrue(demo.alertToken(secret))
        assertTrue(demo.alertToken(secret), "a second start keeps the same token")
        val p = identityService.authenticate(secret)
        assertEquals(setOf(TokenScope.ALERTS_INGEST), p.scopes)
        assertEquals(Demo.ADMIN_EMAIL, p.user!!.email)

        // Body of a Grafana webhook contact point.
        val grafana = """
            {"receiver":"mayday","status":"firing","orgId":1,"state":"alerting","title":"[FIRING:1] HighHttpErrorRate","message":"",
             "groupKey":"{}:{}","truncatedAlerts":0,"version":"1","externalURL":"http://localhost:3000/","groupLabels":{},"commonLabels":{},"commonAnnotations":{},
             "alerts":[{"status":"firing","labels":{"alertname":"HighHttpErrorRate","severity":"high","team":"checkout","grafana_folder":"Mayday"},
               "annotations":{"summary":"More than 5% of HTTP requests fail","description":"5xx ratio is 0.12"},
               "startsAt":"2026-11-28T10:00:00Z","endsAt":"0001-01-01T00:00:00Z","generatorURL":"http://localhost:3000/alerting/grafana/abc/view",
               "fingerprint":"8f2c1d6a3b4e5f60","silenceURL":"http://localhost:3000/alerting/silence/new","dashboardURL":"","panelURL":"",
               "values":{"A":0.12},"valueString":"[ var='A' value=0.12 ]"}]}
        """.trimIndent()
        val r = send("POST", "/api/v1/integrations/alertmanager", grafana, mapOf("Authorization" to "Bearer $secret"))
        assertEquals(200, r.statusCode(), r.body())
        assertEquals(1, json(r).jsonObject["created"]!!.jsonPrimitive.int)
        val alert = alertService.list(principal("admin"), AlertFilter(), null, 100).items.single { it.fingerprint.isNotBlank() && it.title == "More than 5% of HTTP requests fail" }
        assertEquals(team.id, alert.teamId)
        assertEquals(Severity.SEV2, alert.severity)
        assertEquals("http://localhost:3000/alerting/grafana/abc/view", alert.externalUrl)
    }

    @Test
    fun `the demo alert token must look like an API token`() = runBlocking {
        assertFalse(demo.alertToken("local-monitoring-token-without-prefix"))
        assertFalse(demo.alertToken("mdy_short"))
    }
}
