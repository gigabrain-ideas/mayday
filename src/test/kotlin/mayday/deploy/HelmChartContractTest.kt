package mayday.deploy

import org.yaml.snakeyaml.Yaml
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals

/** The HTTPRoute of the chart has one path prefix per gRPC service (Gateway API prefixes match whole path segments). */
class HelmChartContractTest {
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
}
