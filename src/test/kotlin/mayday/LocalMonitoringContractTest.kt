package mayday

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.alerting.domain.model.AlertFilter
import mayday.organization.domain.services.asCaller
import mayday.shared.application.telemetry.BrowserTraces
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.telemetry.TelemetryConfiguration
import mayday.shared.infrastructure.testcontainers.Keycloak
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.server.observation.ServerRequestObservationContext
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The local monitoring stack (compose.yaml): the web interface sends its spans through Mayday to the collector, and
 * Grafana alerting sends alerts to the Alertmanager intake with the token of its service account. The relay points at the
 * fake collector, so the app's own exporters stay off and [received] holds relayed payloads only.
 */
@TestPropertySource(
    properties = [
        "mayday.test.context=local-monitoring-contract",
        "mayday.telemetry.browser=true",
        "management.tracing.export.enabled=false",
        "management.logging.export.enabled=false",
    ],
)
class LocalMonitoringContractTest : ServerContract() {
    class Received(
        val path: String,
        val contentType: String?,
        val body: ByteArray,
    )

    companion object {
        val received = CopyOnWriteArrayList<Received>()

        @Volatile var collectorStatus = 200
        private val collector: HttpServer by lazy {
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { ex ->
                    received += Received(ex.requestURI.path, ex.requestHeaders.getFirst("Content-Type"), ex.requestBody.readAllBytes())
                    ex.sendResponseHeaders(collectorStatus, -1)
                    ex.close()
                }
                start()
            }
        }

        @DynamicPropertySource
        @JvmStatic
        fun endpoint(registry: DynamicPropertyRegistry) {
            registry.add("mayday.telemetry.endpoint") { "http://127.0.0.1:${collector.address.port}" }
        }
    }

    private val spans =
        """{"resourceSpans":[{"resource":{"attributes":[{
        |"key":"service.name","value":{"stringValue":"mayday-web"}}]},"scopeSpans":[]}]}
        """.trimMargin()

    private fun relay(
        body: String?,
        headers: Map<String, String>,
        contentType: String = "application/json",
    ) = send("POST", BrowserTraces.PATH, body, headers, contentType)

    private fun browser(user: String) = mapOf("Authorization" to "Bearer ${token(user)}")

    @Test
    fun `a signed-in browser sends OTLP spans to the collector traces endpoint`() {
        received.clear()
        collectorStatus = 200
        val r = relay(spans, browser("member"))
        assertEquals(202, r.statusCode(), r.body())
        val got = received.single()
        assertEquals("/v1/traces", got.path)
        assertEquals("application/json", got.contentType)
        assertContentEquals(spans.toByteArray(), got.body)
    }

    @Test
    fun `OTLP protobuf passes unchanged`() {
        received.clear()
        collectorStatus = 200
        val bytes = byteArrayOf(0x0a, 0x00)
        val r =
            http.send(
                java.net.http.HttpRequest
                    .newBuilder(java.net.URI(base + BrowserTraces.PATH))
                    .header("Content-Type", "application/x-protobuf")
                    .header("Authorization", "Bearer ${token("member")}")
                    .POST(
                        java.net.http.HttpRequest.BodyPublishers
                            .ofByteArray(bytes),
                    ).build(),
                java.net.http.HttpResponse.BodyHandlers
                    .ofString(),
            )
        assertEquals(202, r.statusCode(), r.body())
        assertContentEquals(bytes, received.single().body)
    }

    @Test
    fun `the relay refuses callers and payloads that it must not forward`() {
        received.clear()
        collectorStatus = 200
        assertEquals(401, relay(spans, emptyMap()).statusCode())
        assertEquals(401, relay(spans, mapOf("Authorization" to "Bearer not-a-token")).statusCode())
        assertEquals(400, relay(spans, browser("member"), "text/plain").statusCode())
        assertEquals(413, relay("x".repeat(BrowserTraces.MAX_BYTES + 1), browser("member")).statusCode())
        assertTrue(received.isEmpty(), "nothing reaches the collector")
        assertEquals(202, relay("x".repeat(BrowserTraces.MAX_BYTES), browser("member")).statusCode(), "a full batch passes")
    }

    @Test
    fun `a collector failure is unavailable`() {
        received.clear()
        collectorStatus = 500
        try {
            val r = relay(spans, browser("member"))
            assertEquals(503, r.statusCode(), r.body())
            assertEquals("unavailable", json(r).jsonObject["error"]!!.jsonPrimitive.content)
        } finally {
            collectorStatus = 200
        }
    }

    @Test
    fun `probes, scrapes and the relay make no server spans`() {
        val quiet = TelemetryConfiguration().quietPaths()

        fun traced(path: String) =
            quiet.test(
                "http.server.requests",
                ServerRequestObservationContext(MockHttpServletRequest("POST", path), MockHttpServletResponse()),
            )
        for (p in listOf("/metrics", "/livez", "/readyz", "/healthz", BrowserTraces.PATH)) assertFalse(traced(p), p)
        for (p in listOf("/api/v1/alerts", "/mcp", "/mayday.v1.IncidentService/ListIncidents", "/metricsx")) assertTrue(traced(p), p)
    }

    @Test
    fun `the Alertmanager integration sends a Grafana alert to the intake of any team`() =
        runBlocking {
            val r =
                send(
                    "POST",
                    "/api/v1/integrations/alertmanager",
                    grafana("HighHttpErrorRate", team.alertLabel, "More than 5% of HTTP requests fail"),
                    alertmanager,
                )
            assertEquals(200, r.statusCode(), r.body())
            assertEquals(1, json(r).jsonObject["created"]!!.jsonPrimitive.int)
            val alert =
                asCaller(principal("admin")) { alertQueries.list(AlertFilter(), null, 100) }.items.single {
                    it.title ==
                        "More than 5% of HTTP requests fail"
                }
            assertEquals(listOf(team.id), alert.teamIds)
            assertEquals(Severity.SEV2, alert.severity)
            assertEquals("http://localhost:3000/alerting/grafana/abc/view", alert.externalUrl)
        }

    @Test
    fun `the integration reaches every team and gets no account`() =
        runBlocking {
            val accounts = userRepository.count()
            for (t in listOf(team, other)) {
                val r =
                    send(
                        "POST",
                        "/api/v1/alerts",
                        """{"title":"Probe for ${t.alertLabel}","team":"${t.alertLabel}","severity":"SEV3","source":"grafana"}""",
                        alertmanager,
                    )
                assertEquals(201, r.statusCode(), r.body())
            }
            assertEquals(accounts, userRepository.count(), "an integration is no person")
        }

    private val alertmanager get() = mapOf("Authorization" to "Bearer ${Keycloak.clientToken("alertmanager")}")

    /** Body of a Grafana webhook contact point with one firing alert. */
    private fun grafana(
        rule: String,
        team: String,
        summary: String,
    ) = """
        {"receiver":"mayday","status":"firing","orgId":1,"state":"alerting","title":"[FIRING:1] $rule","message":"",
         "groupKey":"{}:{}","truncatedAlerts":0,"version":"1","externalURL":"http://localhost:3000/","groupLabels":{},"commonLabels":{},"commonAnnotations":{},
         "alerts":[{"status":"firing","labels":{"alertname":"$rule","severity":"high","team":"$team","grafana_folder":"Mayday"},
           "annotations":{"summary":"$summary","description":"5xx ratio is 0.12"},
           "startsAt":"2026-11-28T10:00:00Z","endsAt":"0001-01-01T00:00:00Z","generatorURL":"http://localhost:3000/alerting/grafana/abc/view",
           "fingerprint":"8f2c1d6a3b4e5f60","silenceURL":"http://localhost:3000/alerting/silence/new","dashboardURL":"","panelURL":"",
           "values":{"A":0.12},"valueString":"[ var='A' value=0.12 ]"}]}
        """.trimIndent()
}
