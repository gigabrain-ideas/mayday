package mayday.deploy

import mayday.shared.infrastructure.testcontainers.Helm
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
        val required = arrayOf("--set", "secretKey=k,oidc.issuer=https://sso.example.com/realms/acme")
        GenericContainer(Helm.IMAGE)
            .withCreateContainerCmdModifier { it.withEntrypoint("sleep", "300") }
            .withCopyFileToContainer(MountableFile.forHostPath("deploy/helm/mayday"), "/chart")
            .use { helm ->
                helm.start()
                val withDatabase =
                    helm.execInContainer("helm", "template", "/chart", *required, "--set", "database.url=postgresql://db:5432/mayday")
                assertEquals(0, withDatabase.exitCode, withDatabase.stderr)
                assertNotEquals(0, helm.execInContainer("helm", "template", "/chart", *required).exitCode)
            }
    }
}
