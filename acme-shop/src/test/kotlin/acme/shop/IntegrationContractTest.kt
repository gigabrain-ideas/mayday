package acme.shop

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The shop's two HTTP integrations: Mayday's alert intake and Grafana's API. Both run against recording servers. */
class IntegrationContractTest {
    private class Req(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private class Fake(
        val answer: (Req) -> Pair<Int, String>,
    ) {
        val requests = CopyOnWriteArrayList<Req>()
        val server: HttpServer =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { ex ->
                    val r =
                        Req(
                            ex.requestMethod,
                            ex.requestURI.path,
                            ex.requestHeaders.entries.associate {
                                it.key.lowercase() to
                                    it.value.first()
                            },
                            ex.requestBody.readAllBytes().toString(Charsets.UTF_8),
                        )
                    requests += r
                    val (status, body) = answer(r)
                    val bytes = body.toByteArray()
                    ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                    if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
                    ex.close()
                }
                start()
            }
        val base get() = "http://127.0.0.1:${server.address.port}"
    }

    private val fakes = ArrayList<Fake>()

    private fun fake(answer: (Req) -> Pair<Int, String>) = Fake(answer).also { fakes += it }

    @AfterEach
    fun stop() = fakes.forEach { it.server.stop(0) }

    @Test
    fun `alerts go to Mayday's intake with the token and Mayday's answer is read`() {
        val mayday = fake { 201 to """{"alert":{"id":"a1","title":"x"},"created":true,"incidentKey":"INC-7"}""" }
        val d =
            HttpIntake(mayday.base, {
                "token-0123456789abcdef"
            }).send(Signal("Payments fail", "SEV1", "billing", "sentry", "acme-x", labels = mapOf("app" to "acme-shop")))
        assertEquals(Delivery(201, "a1", "INC-7", true), d)
        val r = mayday.requests.single()
        assertEquals("POST" to "/api/v1/alerts", r.method to r.path)
        assertEquals("Bearer token-0123456789abcdef", r.headers["authorization"])
        val body = Json.parseToJsonElement(r.body).jsonObject
        assertEquals("billing", body["team"]!!.jsonPrimitive.content)
        assertEquals("FIRING", body["status"]!!.jsonPrimitive.content)
        assertEquals("acme-x", body["fingerprint"]!!.jsonPrimitive.content)

        val refused =
            HttpIntake(
                fake { 401 to """{"error":"unauthenticated"}""" }.base,
                { "bad" },
            ).send(Signal("t", "SEV3", "sre", "x", "f"))
        assertEquals(401, refused.status)
        assertTrue(refused.error.isNotEmpty())
        assertEquals(
            0,
            HttpIntake("http://127.0.0.1:1", {
                "t"
            }).send(Signal("t", "SEV3", "sre", "x", "f")).status,
            "no Mayday: status 0 and the reason",
        )
    }

    @Test
    fun `Grafana gets the shop's folder, rule group and dashboard, and a second deploy creates nothing new`() {
        var folderExists = false
        val grafana =
            fake { r ->
                when {
                    r.method == "GET" && r.path == "/api/folders/acme-shop" -> {
                        if (folderExists) 200 to "{}" else 404 to "{}"
                    }

                    r.method == "POST" && r.path == "/api/folders" -> {
                        folderExists = true
                        200 to "{}"
                    }

                    else -> {
                        200 to "{}"
                    }
                }
            }
        val setup = GrafanaSetup(grafana.base, token = "glsa_test", prometheusUid = "prom-x", tempoUid = "tempo-x")
        setup.deploy()
        setup.deploy()

        val calls = grafana.requests.map { "${it.method} ${it.path}" }
        assertEquals(
            listOf(
                "GET /api/folders/acme-shop",
                "POST /api/folders",
                "PUT /api/v1/provisioning/folder/acme-shop/rule-groups/acme-shop",
                "POST /api/dashboards/db",
                "GET /api/folders/acme-shop",
                "PUT /api/v1/provisioning/folder/acme-shop/rule-groups/acme-shop",
                "POST /api/dashboards/db",
            ),
            calls,
        )
        assertTrue(grafana.requests.all { it.headers["authorization"] == "Bearer glsa_test" })
        val group = grafana.requests.first { it.method == "PUT" }
        assertEquals("true", group.headers["x-disable-provenance"])
        val rules =
            Json
                .parseToJsonElement(group.body)
                .jsonObject["rules"]!!
                .jsonArray
                .map { it.jsonObject }
        assertEquals(
            setOf("AcmeCheckoutLatencyHigh", "AcmePaymentErrors", "AcmeQueueBacklog", "AcmeLoginFailures"),
            rules
                .map {
                    it["title"]!!.jsonPrimitive.content
                }.toSet(),
        )
        for (rule in rules) {
            val labels = rule["labels"]!!.jsonObject
            assertTrue(labels["team"]!!.jsonPrimitive.content.isNotEmpty(), "Mayday's intake needs the team label")
            assertEquals("acme-shop", labels["app"]!!.jsonPrimitive.content)
            assertEquals(
                "prom-x",
                rule["data"]!!
                    .jsonArray[0]
                    .jsonObject["datasourceUid"]!!
                    .jsonPrimitive.content,
            )
        }
        val dashboard = Json.parseToJsonElement(grafana.requests.first { it.path == "/api/dashboards/db" }.body).jsonObject
        assertEquals("acme-shop", dashboard["folderUid"]!!.jsonPrimitive.content)
        assertEquals("acme-shop", dashboard["dashboard"]!!.jsonObject["uid"]!!.jsonPrimitive.content)
        val text = dashboard.toString()
        assertTrue(text.contains("prom-x") && text.contains("tempo-x") && !text.contains("\${"), "data source uids are filled in")
    }

    @Test
    fun `a folder that another call created at the same time is no error`() {
        val grafana =
            fake { r ->
                if (r.method == "GET") {
                    404 to "{}"
                } else if (r.path == "/api/folders") {
                    409 to "{}"
                } else {
                    200 to "{}"
                }
            }
        GrafanaSetup(grafana.base).deploy()
        assertEquals(4, grafana.requests.size)
    }
}
