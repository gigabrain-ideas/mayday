package mayday.shared.infrastructure.testcontainers

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.MountableFile
import java.nio.file.Path

/** The front-end (nginx with web/nginx and the built web interface in [dist]), like the Dockerfile target "frontend". */
class Frontend(
    dist: Path,
    issuer: String,
) : AutoCloseable {
    private val container: GenericContainer<*> =
        GenericContainer(IMAGE)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("web/nginx")), "/etc/nginx/templates/")
            .withCopyFileToContainer(MountableFile.forHostPath(dist), "/usr/share/nginx/html/")
            .withEnv(mapOf("MAYDAY_OIDC_ISSUER" to issuer, "MAYDAY_WEB_CLIENT_ID" to "mayday-web", "MAYDAY_WEB_SCOPE" to "openid"))
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/healthz").forPort(8080))
            .also { it.start() }

    val port: Int get() = container.getMappedPort(8080)

    override fun close() = container.stop()

    companion object {
        const val IMAGE = "nginxinc/nginx-unprivileged:1.29-alpine"
    }
}
