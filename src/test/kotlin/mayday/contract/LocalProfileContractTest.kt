package mayday.contract

import mayday.MaydayProperties
import mayday.adapters.grpc.GrpcApiProperties
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.core.io.ClassPathResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The "local" profile connects Mayday on the host to the compose stack; without it, the defaults stay safe for production. */
class LocalProfileContractTest {
    private fun environment(local: Boolean, overrides: Map<String, Any> = emptyMap()) = StandardEnvironment().apply {
        propertySources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME)
        propertySources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, overrides))
        val yaml = YamlPropertySourceLoader()
        if (local) yaml.load("local", ClassPathResource("application-local.yaml")).forEach { propertySources.addLast(it) }
        yaml.load("base", ClassPathResource("application.yaml")).forEach { propertySources.addLast(it) }
    }

    private fun props(local: Boolean, overrides: Map<String, Any> = emptyMap()) =
        Binder.get(environment(local, overrides)).bind("mayday", MaydayProperties::class.java).get()

    private fun api(local: Boolean) = Binder.get(environment(local)).bindOrCreate("mayday", GrpcApiProperties::class.java)

    @Test
    fun `the local profile wires PostgreSQL, the collector, Loki, demo data and the fake LLM on localhost`() {
        val p = props(local = true)
        assertEquals("jdbc:postgresql://localhost:5432/mayday", p.database.jdbcUrl)
        assertEquals("mayday", p.database.user)
        assertTrue(p.secretKey.isNotEmpty(), "a database needs a secret key")
        assertTrue(p.demo && p.devLogin)
        assertEquals("mdy_local_monitoring_alert_token", p.demoAlertToken)
        assertEquals("http://localhost:4318", p.telemetry.endpoint)
        assertTrue(p.telemetry.browser)
        assertEquals("reply", p.llm.fake)
        val trace = api(local = true).traceUrlTemplate
        assertTrue(trace.startsWith("http://localhost:3000/explore") && trace.contains("{traceId}"), trace)
        assertEquals("true", environment(local = true).getProperty("management.metrics.distribution.percentiles-histogram[http.server.requests]"))
    }

    @Test
    fun `environment variables override the local profile`() {
        val p = props(local = true, mapOf("MAYDAY_DATABASE_URL" to "postgresql://postgres:5432/mayday", "MAYDAY_LLM_FAKE" to "", "MAYDAY_OTEL_ENDPOINT" to "http://alloy:4318"))
        assertEquals("jdbc:postgresql://postgres:5432/mayday", p.database.jdbcUrl)
        assertEquals("", p.llm.fake, "an empty MAYDAY_LLM_FAKE selects the real provider")
        assertEquals("http://alloy:4318", p.telemetry.endpoint)
    }

    @Test
    fun `without the profile nothing points to local services`() {
        val p = props(local = false)
        assertEquals(null, p.database.jdbcUrl)
        assertEquals("", p.secretKey)
        assertTrue(!p.demo && !p.devLogin)
        assertEquals("", p.llm.fake)
        assertEquals("", p.telemetry.endpoint)
        assertEquals("", api(local = false).traceUrlTemplate)
    }
}
