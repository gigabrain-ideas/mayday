package mayday.infrastructure.testcontainers

import org.testcontainers.Testcontainers
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import java.nio.file.Files
import java.nio.file.Path

/**
 * The gRPC-Web gateway of the local stack (local/envoy/envoy.yaml) in front of a test server on this machine.
 * Only the upstream addresses change: the container reaches the test server through the Testcontainers host tunnel.
 */
class Gateway(httpPort: Int, grpcPort: Int) : AutoCloseable {
    private val container: GenericContainer<*>

    init {
        Testcontainers.exposeHostPorts(httpPort, grpcPort)
        val config = Files.readString(CONFIG)
            .replace("address: host.docker.internal, port_value: 8082", "address: host.testcontainers.internal, port_value: $httpPort")
            .replace("address: host.docker.internal, port_value: 9090", "address: host.testcontainers.internal, port_value: $grpcPort")
        check("host.docker.internal" !in config) { "$CONFIG has upstreams that the test cannot replace" }
        container = GenericContainer(IMAGE)
            .withCopyToContainer(Transferable.of(config), "/etc/envoy/envoy.yaml")
            .withCommand("-c", "/etc/envoy/envoy.yaml")
            .withExposedPorts(8080, 8081)
            .waitingFor(Wait.forHttp("/ready").forPort(8081))
        container.start()
    }

    val url: String get() = "http://${container.host}:${container.getMappedPort(8080)}"

    override fun close() = container.stop()

    companion object {
        const val IMAGE = "envoyproxy/envoy:distroless-v1.40.2"
        val CONFIG: Path = Path.of("local/envoy/envoy.yaml")
    }
}
