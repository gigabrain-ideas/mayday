package mayday.shared.application.grpc

import com.google.protobuf.Empty
import com.google.protobuf.Message
import mayday.ServerContract
import mayday.api.v1.Event
import mayday.api.v1.IncidentRef
import mayday.api.v1.Me
import mayday.api.v1.SubscribeRequest
import mayday.shared.infrastructure.testcontainers.Gateway
import mayday.shared.infrastructure.testcontainers.Keycloak
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.springframework.test.context.TestPropertySource
import java.io.DataInputStream
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Envoy (local/envoy/envoy.yaml) in front of the real server and a front-end: gRPC-Web framing, trailers, streaming, token check, RBAC and the path split. */
@TestPropertySource(properties = ["mayday.test.context=gateway-contract", "mayday.max-streams-per-principal=2000"])
class GatewayContractTest : ServerContract() {
    private lateinit var gateway: Gateway

    @BeforeAll
    fun startGateway() {
        gateway = Gateway(httpPort, grpcPort.port, Path.of("src/test/resources/frontend"))
    }

    @AfterAll
    fun stopGateway() = gateway.close()

    private class Frame(
        val flag: Int,
        val payload: ByteArray,
    ) {
        val trailers: Map<String, String>
            get() =
                payload
                    .toString(Charsets.US_ASCII)
                    .split("\r\n")
                    .filter { it.isNotBlank() }
                    .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
    }

    private fun frame(m: Message): ByteArray {
        val bytes = m.toByteArray()
        return ByteBuffer
            .allocate(5 + bytes.size)
            .put(0)
            .putInt(bytes.size)
            .put(bytes)
            .array()
    }

    private fun readFrame(input: InputStream): Frame? {
        val d = DataInputStream(input)
        val flag = d.read().takeIf { it >= 0 } ?: return null
        val payload = ByteArray(d.readInt()).also { d.readFully(it) }
        return Frame(flag, payload)
    }

    private fun frames(body: ByteArray): List<Frame> = body.inputStream().let { s -> generateSequence { readFrame(s) }.toList() }

    private fun request(
        path: String,
        body: ByteArray,
        bearer: String? = null,
        contentType: String = "application/grpc-web+proto",
    ) = HttpRequest
        .newBuilder(URI(gateway.url + path))
        .header("Content-Type", contentType)
        .header("X-Grpc-Web", "1")
        .apply { bearer?.let { header("Authorization", "Bearer $it") } }
        .POST(HttpRequest.BodyPublishers.ofByteArray(body))
        .build()

    private fun call(
        path: String,
        m: Message,
        bearer: String? = null,
        contentType: String = "application/grpc-web+proto",
    ) = http.send(request(path, frame(m), bearer, contentType), HttpResponse.BodyHandlers.ofByteArray())

    /** gRPC status and trailers: in the trailer frame, or in the headers of a trailers-only answer. */
    private fun trailers(r: HttpResponse<ByteArray>): Map<String, String> =
        frames(r.body()).lastOrNull { it.flag == 0x80 }?.trailers
            ?: r
                .headers()
                .map()
                .filterKeys { it.startsWith("grpc-") || it.startsWith("mayday-") }
                .mapValues { it.value.first() }

    @Test
    fun `a successful call returns a message frame and an OK status`() {
        val r = call("/mayday.v1.AuthService/GetMe", Empty.getDefaultInstance(), token("member"))
        assertEquals(200, r.statusCode())
        assertTrue(
            r
                .headers()
                .firstValue("Content-Type")
                .get()
                .startsWith("application/grpc-web"),
        )
        val message = frames(r.body()).first()
        assertEquals(0, message.flag)
        assertEquals("member@example.com", Me.parseFrom(message.payload).user.email)
        assertEquals("0", trailers(r)["grpc-status"])
    }

    @Test
    fun `the plain grpc-web content type is routed too`() {
        val r = call("/mayday.v1.AuthService/GetAuthConfig", Empty.getDefaultInstance(), contentType = "application/grpc-web")
        assertEquals(200, r.statusCode())
        assertEquals("0", trailers(r)["grpc-status"])
    }

    @Test
    fun `Envoy refuses gRPC calls without a valid Keycloak token before they reach Mayday`() {
        assertEquals("16", trailers(call("/mayday.v1.AuthService/GetMe", Empty.getDefaultInstance()))["grpc-status"])
        assertEquals("16", trailers(call("/mayday.v1.AuthService/GetMe", Empty.getDefaultInstance(), "not-a-token"))["grpc-status"])
        assertEquals(
            "16",
            trailers(call("/mayday.v1.AuthService/GetMe", Empty.getDefaultInstance(), token("member").dropLast(4) + "AAAA"))["grpc-status"],
        )
    }

    @Test
    fun `errors of Mayday carry the status, the message and the domain code`() {
        val missing = call("/mayday.v1.IncidentService/GetIncident", IncidentRef.newBuilder().setRef("INC-424242").build(), token("viewer"))
        assertEquals(200, missing.statusCode())
        val t = trailers(missing)
        assertEquals("5", t["grpc-status"])
        assertEquals("not_found", t["mayday-error-code"])
        assertEquals("Incident not found", URLDecoder.decode(t["grpc-message"], Charsets.UTF_8))
    }

    @Test
    fun `an unknown method is UNIMPLEMENTED`() {
        assertEquals("12", trailers(call("/mayday.v1.AuthService/Nope", Empty.getDefaultInstance(), token("member")))["grpc-status"])
    }

    @Test
    fun `server streaming delivers frames before the stream ends`() {
        val resp =
            http.send(
                request("/mayday.v1.EventService/Subscribe", frame(SubscribeRequest.getDefaultInstance()), token("viewer")),
                HttpResponse.BodyHandlers.ofInputStream(),
            )
        assertEquals(200, resp.statusCode())
        resp.body().use { input ->
            val first = CompletableFuture.supplyAsync { readFrame(input) }.get(5, TimeUnit.SECONDS)!!
            assertEquals(0, first.flag)
            assertEquals("ping", Event.parseFrom(first.payload).type)
        }
    }

    @Test
    fun `1,100 browser tabs hold a live stream in a major outage and the next call still gets its answer`() {
        val subscribe = request("/mayday.v1.EventService/Subscribe", frame(SubscribeRequest.getDefaultInstance()), token("viewer"))
        val tabs = List(1_100) { http.sendAsync(subscribe, HttpResponse.BodyHandlers.ofInputStream()) }
        try {
            val answers = tabs.map { it.get(60, TimeUnit.SECONDS) }
            assertEquals(mapOf(200 to 1_100), answers.groupingBy { it.statusCode() }.eachCount())
            val first = CompletableFuture.supplyAsync { answers.map { Event.parseFrom(readFrame(it.body())!!.payload).type } }
            assertEquals(List(1_100) { "ping" }, first.get(60, TimeUnit.SECONDS))
            assertEquals("0", trailers(call("/mayday.v1.AuthService/GetMe", Empty.getDefaultInstance(), token("member")))["grpc-status"])
        } finally {
            tabs.forEach { tab -> tab.thenAccept { it.body().close() } }
        }
    }

    @Test
    fun `the web interface and its settings come from the front-end`() {
        val page = http.send(HttpRequest.newBuilder(URI(gateway.url + "/incidents")).build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(200, page.statusCode())
        assertTrue(page.body().contains("<div id=\"root\">"), page.body())
        assertTrue(
            page
                .headers()
                .firstValue("Content-Security-Policy")
                .get()
                .contains("frame-ancestors 'none'"),
        )
        val config = http.send(HttpRequest.newBuilder(URI(gateway.url + "/config.json")).build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(200, config.statusCode())
        assertTrue(config.body().contains("\"issuer\":\"${Keycloak.issuer}\""), config.body())
    }

    @Test
    fun `the HTTP API passes with a token, and Mayday's probes and metrics are not reachable`() {
        val body = """{"title":"Through Envoy","team":"checkout"}"""

        fun alert(bearer: String?) =
            http.send(
                HttpRequest
                    .newBuilder(URI(gateway.url + "/api/v1/alerts"))
                    .header("Content-Type", "application/json")
                    .apply { bearer?.let { header("Authorization", "Bearer $it") } }
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(401, alert(null).statusCode())
        val created = alert(token("member"))
        assertEquals(201, created.statusCode(), created.body())
        for (path in listOf("/livez", "/readyz", "/metrics")) {
            val r = http.send(HttpRequest.newBuilder(URI(gateway.url + path)).build(), HttpResponse.BodyHandlers.ofString())
            assertTrue(r.body().contains("<div id=\"root\">"), "$path: ${r.body().take(100)}")
        }
    }
}
