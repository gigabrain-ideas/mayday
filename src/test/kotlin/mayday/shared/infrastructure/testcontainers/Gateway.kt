package mayday.shared.infrastructure.testcontainers

import org.testcontainers.Testcontainers
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

/**
 * Envoy of the local stack (local/envoy/envoy.yaml) in front of a test server on this machine, with a [Frontend] for [dist].
 * Only the addresses change: the issuer and signing keys of the test [Keycloak], and the host fallback through the Testcontainers host tunnel.
 * The Mayday container of compose.yaml does not exist here, so every call proves that the gateway falls back to a Mayday on the host.
 */
class Gateway(
    httpPort: Int,
    grpcPort: Int,
    dist: Path,
) : AutoCloseable {
    private val frontend = Frontend(dist, Keycloak.issuer)
    private val container: GenericContainer<*>

    init {
        val keycloakPort = URI(Keycloak.issuer).port
        Testcontainers.exposeHostPorts(httpPort, grpcPort, frontend.port, keycloakPort)
        val host = "host.testcontainers.internal"
        val config =
            Files
                .readString(CONFIG)
                .replace("issuer: $ISSUER", "issuer: ${Keycloak.issuer}")
                .replace("exact: $ISSUER", "exact: ${Keycloak.issuer}")
                .replace("uri: http://keycloak:8081/", "uri: http://$host:$keycloakPort/")
                .replace("address: keycloak, port_value: 8081", "address: $host, port_value: $keycloakPort")
                .replace("address: frontend, port_value: 8080", "address: $host, port_value: ${frontend.port}")
                .replace("address: host.docker.internal, port_value: 8082", "address: $host, port_value: $httpPort")
                .replace("address: host.docker.internal, port_value: 9090", "address: $host, port_value: $grpcPort")
        check(
            listOf("host.docker.internal", "keycloak:8081", "address: frontend", ISSUER).none {
                it in config
            },
        ) { "$CONFIG has addresses that the test cannot replace" }
        container =
            GenericContainer(IMAGE)
                .withCopyToContainer(Transferable.of(config), "/etc/envoy/envoy.yaml")
                .withCommand("-c", "/etc/envoy/envoy.yaml")
                .withExposedPorts(8080, 8081)
                .waitingFor(Wait.forHttp("/ready").forPort(8081))
        container.start()
    }

    val url: String get() = "http://${container.host}:${container.getMappedPort(8080)}"

    override fun close() {
        container.stop()
        frontend.close()
    }

    companion object {
        const val IMAGE = "envoyproxy/envoy:distroless-v1.40.2"
        const val ISSUER = "http://localhost:8081/realms/mayday"
        val CONFIG: Path = Path.of("local/envoy/envoy.yaml")
    }
}
