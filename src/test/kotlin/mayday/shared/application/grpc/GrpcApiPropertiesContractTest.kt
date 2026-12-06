package mayday.shared.application.grpc

import org.springframework.boot.context.properties.bind.BindException
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.boot.grpc.server.autoconfigure.GrpcServerProperties
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.core.io.ClassPathResource
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Spring Boot binds the gRPC API settings from application.yaml and the MAYDAY_* variables. The variable names stay stable. */
class GrpcApiPropertiesContractTest {
    private fun environment(variables: Map<String, Any> = emptyMap()) =
        StandardEnvironment().apply {
            propertySources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME)
            propertySources.replace(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables),
            )
            YamlPropertySourceLoader().load("base", ClassPathResource("application.yaml")).forEach { propertySources.addLast(it) }
        }

    private fun api(variables: Map<String, Any> = emptyMap()) =
        Binder.get(environment(variables)).bindOrCreate("mayday", GrpcApiProperties::class.java)

    @Test
    fun `each MAYDAY variable binds to its setting`() {
        val p =
            api(
                mapOf(
                    "MAYDAY_MAX_STREAMS_PER_PRINCIPAL" to "3",
                    "MAYDAY_LIVE_PING_INTERVAL" to "10s",
                    "MAYDAY_TRACE_URL_TEMPLATE" to "https://grafana.example.com/explore?traceId={traceId}",
                ),
            )
        assertEquals(GrpcApiProperties(3, Duration.ofSeconds(10), "https://grafana.example.com/explore?traceId={traceId}"), p)
    }

    @Test
    fun `a value that is not a number or not positive stops the start`() {
        assertFailsWith<BindException> { api(mapOf("MAYDAY_MAX_STREAMS_PER_PRINCIPAL" to "many")) }
        assertFailsWith<BindException> { api(mapOf("MAYDAY_MAX_STREAMS_PER_PRINCIPAL" to "0")) }
        assertFailsWith<BindException> { api(mapOf("MAYDAY_LIVE_PING_INTERVAL" to "0s")) }
    }

    @Test
    fun `MAYDAY_GRPC_PORT sets the native gRPC port`() {
        val server =
            Binder
                .get(
                    environment(mapOf("MAYDAY_GRPC_PORT" to "9443")),
                ).bind("spring.grpc.server", GrpcServerProperties::class.java)
                .get()
        assertEquals(9443, server.port)
    }
}
