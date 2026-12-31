package mayday.deploy

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.yaml.snakeyaml.Yaml
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The gateway of the local stack sends Mayday paths to the Mayday container of compose.yaml. When that container does not run,
 * it sends them to a Mayday on the host (`make stack`, the IDE) through `host.docker.internal`. Health checks select the live one.
 * Docker Desktop resolves the host name to an IPv4 and an IPv6 address, and compose publishes Mayday on IPv4 loopback: Envoy must use IPv4.
 */
class LocalGatewayContractTest {
    private val compose = yaml(COMPOSE)
    private val envoy = yaml(ENVOY)
    private val clusters = envoy.map("static_resources").maps("clusters").associateBy { it["name"] }

    enum class Upstream(
        val cluster: String,
        val containerPort: Int,
        val hostPort: Int,
    ) {
        HTTP("mayday_http", 8080, 8082),
        GRPC("mayday_grpc", 9090, 9090),
    }

    @Test
    fun `compose publishes the HTTP port of Mayday on IPv4 loopback only`() {
        assertContains(compose.map("services").map("mayday").strings("ports"), MAYDAY_HTTP_PORT)
    }

    @ParameterizedTest
    @EnumSource(Upstream::class)
    fun `the Mayday container comes first`(upstream: Upstream) {
        assertEquals(listOf(CONTAINER to upstream.containerPort), sockets(upstream, priority = 0))
    }

    @ParameterizedTest
    @EnumSource(Upstream::class)
    fun `a Mayday on the host is the fallback`(upstream: Upstream) {
        assertEquals(listOf(HOST to upstream.hostPort), sockets(upstream, priority = 1))
    }

    @ParameterizedTest
    @EnumSource(Upstream::class)
    fun `the gateway health-checks Mayday`(upstream: Upstream) {
        val check = cluster(upstream).maps("health_checks").single()
        when (upstream) {
            Upstream.HTTP -> assertEquals(READINESS, check.map("http_health_check")["path"])
            Upstream.GRPC -> assertNotNull(check["grpc_health_check"], "gRPC uses the gRPC health service of Mayday")
        }
    }

    /** Envoy allows 1,024 open requests when a cluster sets no limit, and each open tab holds one. */
    @ParameterizedTest
    @EnumSource(Upstream::class)
    fun `each client that the gateway accepts can have an open request to Mayday`(upstream: Upstream) {
        val accepted =
            envoy
                .map("overload_manager")
                .maps("resource_monitors")
                .single()
                .map("typed_config")["max_active_downstream_connections"]
        val limits = cluster(upstream).map("circuit_breakers").maps("thresholds").single()
        for (limit in REQUEST_LIMITS) assertEquals(accepted, limits[limit], limit)
    }

    @Test
    fun `every gateway upstream on the host prefers IPv4`() {
        val onHost = clusters.values.filter { cluster -> endpoints(cluster).any { socket(it).first == HOST } }
        assertEquals(Upstream.entries.map { it.cluster }.toSet(), onHost.map { it["name"] }.toSet())
        for (cluster in onHost) assertTrue(cluster["dns_lookup_family"] in IPV4_FIRST, "${cluster["name"]} must prefer IPv4")
    }

    private fun cluster(upstream: Upstream) = assertNotNull(clusters[upstream.cluster], "cluster ${upstream.cluster}")

    private fun sockets(
        upstream: Upstream,
        priority: Int,
    ): List<Pair<String, Int>> =
        cluster(upstream)
            .map("load_assignment")
            .maps("endpoints")
            .filter { (it["priority"] ?: 0) == priority }
            .flatMap { it.maps("lb_endpoints") }
            .map { socket(it) }

    private companion object {
        val COMPOSE: Path = Path.of("compose.yaml")
        val ENVOY: Path = Path.of("local/envoy/envoy.yaml")
        const val CONTAINER = "mayday"
        const val HOST = "host.docker.internal"
        const val READINESS = "/readyz"
        const val MAYDAY_HTTP_PORT = "127.0.0.1:8082:8080"
        val REQUEST_LIMITS = listOf("max_connections", "max_pending_requests", "max_requests")
        val IPV4_FIRST = setOf("V4_PREFERRED", "V4_ONLY")

        fun yaml(path: Path): Map<String, Any?> = Yaml().load(path.readText())

        fun endpoints(cluster: Map<String, Any?>) = cluster.map("load_assignment").maps("endpoints").flatMap { it.maps("lb_endpoints") }

        fun socket(lbEndpoint: Map<String, Any?>): Pair<String, Int> =
            lbEndpoint
                .map("endpoint")
                .map("address")
                .map("socket_address")
                .let { it["address"].toString() to it["port_value"] as Int }

        @Suppress("UNCHECKED_CAST")
        fun Map<String, Any?>.map(key: String) = this[key] as Map<String, Any?>

        @Suppress("UNCHECKED_CAST")
        fun Map<String, Any?>.maps(key: String) = this[key] as List<Map<String, Any?>>

        @Suppress("UNCHECKED_CAST")
        fun Map<String, Any?>.strings(key: String) = this[key] as List<String>
    }
}
