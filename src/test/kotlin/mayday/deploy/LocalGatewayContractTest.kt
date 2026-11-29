package mayday.deploy

import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.yaml.snakeyaml.Yaml

/**
 * The gateway of the local stack reaches Mayday on the host ports through `host.docker.internal`. Docker Desktop resolves that name to an
 * IPv4 and an IPv6 address, and compose publishes the HTTP port of Mayday on IPv4 loopback only. Envoy must use the IPv4 address.
 */
class LocalGatewayContractTest {
    private val compose = yaml(COMPOSE)
    private val envoy = yaml(ENVOY)

    @Test
    fun `compose publishes the HTTP port of Mayday on IPv4 loopback only`() {
        assertContains(compose.map("services").map("mayday").strings("ports"), MAYDAY_HTTP_PORT)
    }

    @Test
    fun `every gateway upstream on the host prefers IPv4`() {
        val onHost = envoy.map("static_resources").maps("clusters").filter { HOST in addresses(it) }
        assertEquals(setOf("mayday_http", "mayday_grpc"), onHost.map { it["name"] }.toSet())
        for (cluster in onHost) assertTrue(cluster["dns_lookup_family"] in IPV4_FIRST, "${cluster["name"]} must prefer IPv4")
    }

    private fun addresses(cluster: Map<String, Any?>): List<String> =
        cluster.map("load_assignment").maps("endpoints").flatMap { it.maps("lb_endpoints") }
            .map { it.map("endpoint").map("address").map("socket_address")["address"].toString() }

    private companion object {
        val COMPOSE: Path = Path.of("compose.yaml")
        val ENVOY: Path = Path.of("local/envoy/envoy.yaml")
        const val HOST = "host.docker.internal"
        const val MAYDAY_HTTP_PORT = "127.0.0.1:8082:8080"
        val IPV4_FIRST = setOf("V4_PREFERRED", "V4_ONLY")

        fun yaml(path: Path): Map<String, Any?> = Yaml().load(path.readText())

        @Suppress("UNCHECKED_CAST")
        fun Map<String, Any?>.map(key: String) = this[key] as Map<String, Any?>

        @Suppress("UNCHECKED_CAST")
        fun Map<String, Any?>.maps(key: String) = this[key] as List<Map<String, Any?>>

        @Suppress("UNCHECKED_CAST")
        fun Map<String, Any?>.strings(key: String) = this[key] as List<String>
    }
}
