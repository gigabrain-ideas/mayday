package mayday.deploy

import mayday.shared.infrastructure.testcontainers.Helm
import org.testcontainers.containers.Container
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.MountableFile
import org.yaml.snakeyaml.Yaml
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class HelmChartContractTest {
    /** Gateway API prefixes match whole path segments, so the HTTPRoute has one path prefix per gRPC service. */
    @Test
    fun `the route lists each gRPC service of the API`() {
        val values = Yaml().load<Map<String, Any>>(Path.of("deploy/helm/mayday/values.yaml").readText())

        @Suppress("UNCHECKED_CAST")
        val routed = ((values["route"] as Map<String, Any>)["grpcServices"] as List<String>).sorted()
        val declared =
            Files
                .list(Path.of("proto/mayday/v1"))
                .use { files ->
                    files
                        .filter { it.toString().endsWith(".proto") }
                        .toList()
                        .flatMap { f ->
                            Regex("""^service (\w+)""", RegexOption.MULTILINE).findAll(f.readText()).map { it.groupValues[1] }.toList()
                        }
                }.sorted()
        assertEquals(declared, routed)
    }

    @Test
    fun `an operator installs the chart without a database and Helm refuses, because a restart would lose all incidents`() {
        val (withDatabase, withoutDatabase) = render(DATABASE) to render()
        assertEquals(0, withDatabase.exitCode, withDatabase.stderr)
        assertNotEquals(0, withoutDatabase.exitCode)
    }

    /** Envoy allows 1,024 open requests when a cluster sets no limit, and each open tab holds one. */
    @Test
    fun `an operator raises the connections of a pod and Envoy lets as many requests through to Mayday`() {
        val chart = render(DATABASE, "envoy.maxConnections=60000")
        assertEquals(0, chart.exitCode, chart.stderr)
        val config =
            Yaml()
                .loadAll(chart.stdout)
                .filterIsInstance<Map<String, Any?>>()
                .firstNotNullOf { (it["data"] as? Map<*, *>)?.get("envoy.yaml") as String? }
        val clusters =
            Yaml()
                .load<Map<String, Map<String, List<Map<String, Any?>>>>>(config)
                .getValue("static_resources")
                .getValue("clusters")
        val limit = mapOf("max_connections" to 60000, "max_pending_requests" to 60000, "max_requests" to 60000)
        for (upstream in listOf("mayday_http", "mayday_grpc")) {
            val cluster = clusters.single { it["name"] == upstream }
            assertEquals<Any?>(mapOf("thresholds" to listOf(limit)), cluster["circuit_breakers"], upstream)
        }
    }

    private fun render(vararg values: String): Container.ExecResult =
        GenericContainer(Helm.IMAGE)
            .withCreateContainerCmdModifier { it.withEntrypoint("sleep", "300") }
            .withCopyFileToContainer(MountableFile.forHostPath("deploy/helm/mayday"), "/chart")
            .use { helm ->
                helm.start()
                helm.execInContainer("helm", "template", "/chart", "--set", (REQUIRED + values).joinToString(","))
            }

    private companion object {
        val REQUIRED = listOf("secretKey=k", "oidc.issuer=https://sso.example.com/realms/acme")
        const val DATABASE = "database.url=postgresql://db:5432/mayday"
    }
}
