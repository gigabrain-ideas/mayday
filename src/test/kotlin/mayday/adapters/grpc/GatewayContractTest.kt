package mayday.adapters.grpc

import com.google.protobuf.Empty
import com.google.protobuf.Message
import java.io.DataInputStream
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import mayday.ServerContract
import mayday.api.v1.Event
import mayday.api.v1.IncidentRef
import mayday.api.v1.Me
import mayday.api.v1.SubscribeRequest
import mayday.infrastructure.testcontainers.Gateway
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.springframework.test.context.TestPropertySource

/** The gRPC-Web gateway (Envoy, local/envoy/envoy.yaml) in front of the real server: framing, trailers, streaming and pass-through. */
@TestPropertySource(properties = ["mayday.test.context=gateway-contract"])
class GatewayContractTest : ServerContract() {
    private lateinit var gateway: Gateway

    @BeforeAll
    fun startGateway() { gateway = Gateway(httpPort, grpcPort.port) }

    @AfterAll
    fun stopGateway() = gateway.close()

    private class Frame(val flag: Int, val payload: ByteArray) {
        val trailers: Map<String, String>
            get() = payload.toString(Charsets.US_ASCII).split("\r\n").filter { it.isNotBlank() }
                .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
    }

    private fun frame(m: Message): ByteArray {
        val bytes = m.toByteArray()
        return ByteBuffer.allocate(5 + bytes.size).put(0).putInt(bytes.size).put(bytes).array()
    }

    private fun readFrame(input: InputStream): Frame? {
        val d = DataInputStream(input)
        val flag = d.read().takeIf { it >= 0 } ?: return null
        val payload = ByteArray(d.readInt()).also { d.readFully(it) }
        return Frame(flag, payload)
    }

    private fun frames(body: ByteArray): List<Frame> = body.inputStream().let { s -> generateSequence { readFrame(s) }.toList() }

    private fun request(path: String, body: ByteArray, bearer: String? = null, contentType: String = "application/grpc-web+proto") =
        HttpRequest.newBuilder(URI(gateway.url + path)).header("Content-Type", contentType).header("X-Grpc-Web", "1")
            .apply { bearer?.let { header("Authorization", "Bearer $it") } }
            .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build()

    private fun call(path: String, m: Message, bearer: String? = null, contentType: String = "application/grpc-web+proto") =
        http.send(request(path, frame(m), bearer, contentType), HttpResponse.BodyHandlers.ofByteArray())

    /** gRPC status and trailers: in the trailer frame, or in the headers of a trailers-only answer. */
    private fun trailers(r: HttpResponse<ByteArray>): Map<String, String> =
        frames(r.body()).lastOrNull { it.flag == 0x80 }?.trailers
            ?: r.headers().map().filterKeys { it.startsWith("grpc-") || it.startsWith("mayday-") }.mapValues { it.value.first() }

    @Test
    fun `a successful call returns a message frame and an OK status`() {
        val r = call("/mayday.v1.AuthService/GetMe", Empty.getDefaultInstance(), token("member"))
        assertEquals(200, r.statusCode())
        assertTrue(r.headers().firstValue("Content-Type").get().startsWith("application/grpc-web"))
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
    fun `errors carry the status, the message and the domain code`() {
        val unauth = trailers(call("/mayday.v1.AuthService/GetMe", Empty.getDefaultInstance()))
        assertEquals("16", unauth["grpc-status"])
        assertEquals("unauthenticated", unauth["mayday-error-code"])

        val missing = call("/mayday.v1.IncidentService/GetIncident", IncidentRef.newBuilder().setRef("INC-424242").build(), token("viewer"))
        assertEquals(200, missing.statusCode())
        val t = trailers(missing)
        assertEquals("5", t["grpc-status"])
        assertEquals("not_found", t["mayday-error-code"])
        assertEquals("Incident not found", URLDecoder.decode(t["grpc-message"], Charsets.UTF_8))
    }

    @Test
    fun `an unknown method is UNIMPLEMENTED`() {
        assertEquals("12", trailers(call("/mayday.v1.AuthService/Nope", Empty.getDefaultInstance()))["grpc-status"])
    }

    @Test
    fun `server streaming delivers frames before the stream ends`() {
        val resp = http.send(request("/mayday.v1.EventService/Subscribe", frame(SubscribeRequest.getDefaultInstance()), token("viewer")), HttpResponse.BodyHandlers.ofInputStream())
        assertEquals(200, resp.statusCode())
        resp.body().use { input ->
            val first = CompletableFuture.supplyAsync { readFrame(input) }.get(5, TimeUnit.SECONDS)!!
            assertEquals(0, first.flag)
            assertEquals("ping", Event.parseFrom(first.payload).type)
        }
    }

    @Test
    fun `the web interface, the HTTP API and the probes pass through to the HTTP port`() {
        val page = http.send(HttpRequest.newBuilder(URI(gateway.url + "/incidents")).build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(200, page.statusCode())
        assertTrue(page.headers().firstValue("Content-Type").get().startsWith("text/html"))
        assertEquals(200, http.send(HttpRequest.newBuilder(URI(gateway.url + "/livez")).build(), HttpResponse.BodyHandlers.ofString()).statusCode())
        val alert = http.send(HttpRequest.newBuilder(URI(gateway.url + "/api/v1/alerts")).header("Authorization", "Bearer ${token("member")}")
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("""{"title":"Through the gateway","team":"checkout"}""")).build(),
            HttpResponse.BodyHandlers.ofString())
        assertEquals(201, alert.statusCode(), alert.body())
    }
}
