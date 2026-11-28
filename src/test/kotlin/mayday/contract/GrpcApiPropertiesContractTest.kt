package mayday.contract

import mayday.adapters.grpc.GrpcApiProperties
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
    private fun environment(variables: Map<String, Any> = emptyMap()) = StandardEnvironment().apply {
        propertySources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME)
        propertySources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables))
        YamlPropertySourceLoader().load("base", ClassPathResource("application.yaml")).forEach { propertySources.addLast(it) }
    }

    private fun api(variables: Map<String, Any> = emptyMap()) =
        Binder.get(environment(variables)).bindOrCreate("mayday", GrpcApiProperties::class.java)

    @Test
    fun `without variables the defaults apply`() {
        assertEquals(GrpcApiProperties(), api())
        assertEquals(100_000, api().maxLiveConnections)
        assertEquals(10, api().maxStreamsPerPrincipal)
        assertEquals(Duration.ofSeconds(25), api().livePingInterval)
        assertEquals("", api().traceUrlTemplate)
    }

    @Test
    fun `each MAYDAY variable binds to its setting`() {
        val p = api(mapOf(
            "MAYDAY_MAX_LIVE_CONNECTIONS" to "5000",
            "MAYDAY_MAX_STREAMS_PER_PRINCIPAL" to "3",
            "MAYDAY_LIVE_PING_INTERVAL" to "10s",
            "MAYDAY_TRACE_URL_TEMPLATE" to "https://grafana.example.com/explore?traceId={traceId}",
        ))
        assertEquals(GrpcApiProperties(5000, 3, Duration.ofSeconds(10), "https://grafana.example.com/explore?traceId={traceId}"), p)
    }

    @Test
    fun `a ping interval without a unit is seconds`() {
        assertEquals(Duration.ofSeconds(25), api(mapOf("MAYDAY_LIVE_PING_INTERVAL" to "25")).livePingInterval)
        assertEquals(Duration.ofMillis(300), api(mapOf("MAYDAY_LIVE_PING_INTERVAL" to "300ms")).livePingInterval)
    }

    @Test
    fun `a value that is not a number or not positive stops the start`() {
        assertFailsWith<BindException> { api(mapOf("MAYDAY_MAX_LIVE_CONNECTIONS" to "many")) }
        assertFailsWith<BindException> { api(mapOf("MAYDAY_MAX_STREAMS_PER_PRINCIPAL" to "0")) }
        assertFailsWith<BindException> { api(mapOf("MAYDAY_LIVE_PING_INTERVAL" to "0s")) }
    }

    @Test
    fun `native gRPC connections have keepalive and age limits`() {
        val server = Binder.get(environment()).bind("spring.grpc.server", GrpcServerProperties::class.java).get()
        assertEquals(9090, server.port)
        assertEquals("mayday-inprocess", server.inprocess.name)
        assertEquals(Duration.ofSeconds(60), server.keepalive.time)
        assertEquals(Duration.ofSeconds(20), server.keepalive.timeout)
        assertEquals(Duration.ofSeconds(20), server.keepalive.permit.time)
        assertEquals(Duration.ofMinutes(30), server.keepalive.connection.maxAge)
        assertEquals(Duration.ofMinutes(5), server.keepalive.connection.gracePeriod)
        assertEquals(Duration.ofMinutes(10), server.keepalive.connection.maxIdleTime)
    }

    @Test
    fun `MAYDAY_GRPC_PORT sets the native gRPC port`() {
        val server = Binder.get(environment(mapOf("MAYDAY_GRPC_PORT" to "9443"))).bind("spring.grpc.server", GrpcServerProperties::class.java).get()
        assertEquals(9443, server.port)
    }
}
