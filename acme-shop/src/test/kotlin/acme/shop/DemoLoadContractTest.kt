package acme.shop

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.io.TempDir
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.tools.ToolProvider
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals

/** The demo load, with Mayday's real load generator, the Keycloak of the local stack, and a gateway that records the calls. */
class DemoLoadContractTest {
    private class Call(
        val at: Instant,
        val token: JsonObject?,
    )

    private val calls = CopyOnWriteArrayList<Call>()

    /** Answers each gRPC-Web call with an empty message. A live stream ends at once, so its user soon opens the next one. */
    private val gateway =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newVirtualThreadPerTaskExecutor()
            createContext("/mayday.v1.") { exchange ->
                calls +=
                    Call(
                        Instant.now(),
                        exchange.requestHeaders
                            .getFirst("Authorization")
                            ?.removePrefix("Bearer ")
                            ?.let(::claims),
                    )
                val end = "grpc-status:0\r\n".toByteArray()
                exchange.requestBody.readAllBytes()
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { it.write(byteArrayOf(-128, 0, 0, 0, end.size.toByte()) + end) }
            }
            start()
        }

    private fun claims(token: String) = Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(token.split('.')[1]))).jsonObject

    /** The realm of the local stack. Its access tokens live 4 seconds here. */
    private val keycloak =
        GenericContainer("quay.io/keycloak/keycloak:26.8.2")
            .withCommand("start-dev", "--import-realm", "--http-port=8081")
            .withEnv(mapOf("KC_BOOTSTRAP_ADMIN_USERNAME" to "admin", "KC_BOOTSTRAP_ADMIN_PASSWORD" to "admin"))
            .withCopyToContainer(
                Transferable.of(
                    JsonObject(
                        Json.parseToJsonElement(Path.of("../local/keycloak/mayday-realm.json").readText()).jsonObject +
                            ("accessTokenLifespan" to Json.parseToJsonElement("4")),
                    ).toString(),
                ),
                "/opt/keycloak/data/import/mayday-realm.json",
            ).withExposedPorts(8081)
            .waitingFor(Wait.forHttp("/realms/mayday").withStartupTimeout(Duration.ofMinutes(3)))

    @Test
    fun `each virtual user of the demo load signs in with an own account and renews the token before it expires`(
        @TempDir classes: Path,
    ) {
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", "$classes", "../load/LoadGen.java"))
        keycloak.start()
        val load =
            LoadRunner(
                "http://127.0.0.1:${gateway.address.port}",
                "http://${keycloak.host}:${keycloak.getMappedPort(8081)}/realms/mayday/protocol/openid-connect/token",
                null,
                "$classes",
                null,
            )
        try {
            assertEquals(null, load.start(LoadSettings(users = 3, rampSeconds = 0, durationSeconds = 60)))
            runBlocking {
                // A call 10 seconds after the first one needs a second token at least.
                withTimeout(60_000) {
                    while (calls.none { it.at.isAfter(calls.first().at.plusSeconds(10)) }) {
                        check(load.running) { load.output.joinToString("\n") }
                        delay(100)
                    }
                }
            }
        } finally {
            load.stop()
            gateway.stop(0)
            keycloak.stop()
        }
        assertEquals(
            setOf("lg-demo-0@load.test", "lg-demo-1@load.test", "lg-demo-2@load.test"),
            calls
                .map {
                    it.token
                        ?.get("email")
                        ?.jsonPrimitive
                        ?.content
                }.toSet(),
        )
        // Mayday knows a person by this id. It stays the same in a new Keycloak, so the people of an earlier demo load can come back.
        assertEquals(
            (0..2).map { "${UUID.nameUUIDFromBytes("lg-demo-$it".toByteArray())}" }.toSet(),
            calls
                .map {
                    it.token
                        ?.get("sub")
                        ?.jsonPrimitive
                        ?.content
                }.toSet(),
        )
        assertEquals(
            emptyList(),
            calls.filterNot {
                it.token != null &&
                    Instant
                        .ofEpochSecond(
                            it.token
                                .getValue("exp")
                                .jsonPrimitive.long,
                        ).isAfter(it.at)
            },
        )
    }
}
