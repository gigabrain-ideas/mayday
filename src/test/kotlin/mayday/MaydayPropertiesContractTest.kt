package mayday

import org.springframework.boot.context.properties.bind.BindException
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.core.io.ClassPathResource
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * application.yaml holds every value of MaydayProperties. Spring Boot binds each MAYDAY_* variable to its setting by name,
 * so the variable names of a deployment (Helm, Terraform, compose) stay the same without a placeholder per setting.
 */
class MaydayPropertiesContractTest {
    private fun environment(
        variables: Map<String, Any>,
        yaml: Boolean,
    ) = StandardEnvironment().apply {
        propertySources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME)
        propertySources.replace(
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables),
        )
        if (yaml) YamlPropertySourceLoader().load("base", ClassPathResource("application.yaml")).forEach { propertySources.addLast(it) }
    }

    private fun props(
        variables: Map<String, Any> = emptyMap(),
        yaml: Boolean = true,
    ) = Binder.get(environment(variables, yaml)).bind("mayday", MaydayProperties::class.java).get()

    @Test
    fun `without variables the values of application yaml apply`() {
        val p = props()
        assertEquals("http://localhost:8080", p.publicUrl)
        assertEquals("./data", p.dataDir)
        assertEquals(20, p.database.pool)
        assertEquals(3, p.database.reportPool)
        assertEquals(Duration.ofSeconds(10), p.database.reportAcquireTimeout)
        assertEquals("groups", p.groups.claim)
        assertEquals("mayday-web", p.webClientId)
        assertEquals(16, p.agentConcurrency)
        assertEquals(Duration.ofMinutes(5), p.agents.reapInterval)
        assertEquals(Duration.ofMinutes(30), p.agents.staleAfter)
        assertEquals(Duration.ofSeconds(15), p.escalation.tickInterval)
        assertEquals("stdout", p.audit.sinks)
        assertEquals(true, p.audit.reads)
        assertEquals(65_536, p.audit.capacity)
        assertEquals("json", p.audit.http.format)
        assertEquals("Custom-MaydayAudit_CL", p.audit.sentinel.stream)
        assertEquals("https://login.microsoftonline.com", p.audit.sentinel.authority)
        assertEquals(true, p.telemetry.sampleAgentRuns)
        assertEquals(MaydayProperties.Llm(), p.llm)
        assertEquals("", p.secretKey)
    }

    @Test
    fun `each MAYDAY variable binds to its setting`() {
        val p =
            props(
                mapOf(
                    "MAYDAY_PUBLIC_URL" to "https://mayday.example.com",
                    "MAYDAY_DATA_DIR" to "/var/lib/mayday",
                    "MAYDAY_DATABASE_URL" to "postgresql://db:5432/mayday",
                    "MAYDAY_DATABASE_USER" to "u",
                    "MAYDAY_DATABASE_PASSWORD" to "p",
                    "MAYDAY_DATABASE_POOL" to "40",
                    "MAYDAY_DATABASE_REPORT_POOL" to "5",
                    "MAYDAY_SECRET_KEY" to "k",
                    "MAYDAY_DEMO" to "true",
                    "MAYDAY_ADMIN_EMAILS" to "a@example.com",
                    "MAYDAY_GROUPS_CLAIM" to "roles",
                    "MAYDAY_WEB_CLIENT_ID" to "web",
                    "MAYDAY_GROUPS_AUTO_CREATE" to "true",
                    "MAYDAY_GROUPS_FILTER" to "^sre-",
                    "MAYDAY_GROUPS_OWNER_SUFFIX" to "-owners",
                    "MAYDAY_PAGING_WEBHOOK_URL" to "https://pager",
                    "MAYDAY_PAGING_WEBHOOK_SECRET" to "ps",
                    "MAYDAY_PAGING_WEBHOOK_HEADERS" to "x=1",
                    "MAYDAY_LLM_PROVIDER" to "anthropic",
                    "MAYDAY_LLM_MODEL" to "m",
                    "MAYDAY_LLM_BASE_URL" to "https://llm",
                    "MAYDAY_LLM_EFFORT" to "high",
                    "MAYDAY_LLM_ENABLED" to "true",
                    "MAYDAY_LLM_API_KEY" to "key",
                    "MAYDAY_LLM_AUTH_STYLE" to "bearer",
                    "MAYDAY_LLM_CREDENTIAL" to "oauth2",
                    "MAYDAY_LLM_TOKEN_URL" to "https://token",
                    "MAYDAY_LLM_ISSUER" to "https://issuer",
                    "MAYDAY_LLM_GRANT" to "client_credentials",
                    "MAYDAY_LLM_CLIENT_AUTH" to "basic",
                    "MAYDAY_LLM_CLIENT_ID" to "lc",
                    "MAYDAY_LLM_CLIENT_SECRET" to "ls",
                    "MAYDAY_LLM_ASSERTION_FILE" to "/a",
                    "MAYDAY_LLM_TOKEN_FILE" to "/t",
                    "MAYDAY_LLM_SCOPE" to "s",
                    "MAYDAY_LLM_TOKEN_PARAMS" to "audience=g",
                    "MAYDAY_LLM_HEADERS" to "x-h=1",
                    "MAYDAY_LLM_FAKE" to "reply",
                    "MAYDAY_LLM_FAKE_REPLY" to "hi",
                    "MAYDAY_LLM_FAKE_LATENCY" to "800ms",
                    "MAYDAY_AGENT_CONCURRENCY" to "4",
                    "MAYDAY_AGENTS_REAP_INTERVAL" to "1m",
                    "MAYDAY_AGENTS_STALE_AFTER" to "10m",
                    "MAYDAY_ESCALATION_TICK_INTERVAL" to "5s",
                    "MAYDAY_AUDIT_SINKS" to "http,loki",
                    "MAYDAY_AUDIT_READS" to "false",
                    "MAYDAY_AUDIT_KEY" to "ak",
                    "MAYDAY_AUDIT_INSTANCE" to "i1",
                    "MAYDAY_AUDIT_CAPACITY" to "2048",
                    "MAYDAY_AUDIT_FILE" to "/audit.log",
                    "MAYDAY_AUDIT_HTTP_URL" to "https://siem",
                    "MAYDAY_AUDIT_HTTP_HEADERS" to "h=1",
                    "MAYDAY_AUDIT_HTTP_FORMAT" to "cef",
                    "MAYDAY_AUDIT_LOKI_URL" to "https://loki",
                    "MAYDAY_AUDIT_LOKI_TENANT" to "t",
                    "MAYDAY_AUDIT_LOKI_USER" to "lu",
                    "MAYDAY_AUDIT_LOKI_PASSWORD" to "lp",
                    "MAYDAY_AUDIT_LOKI_TOKEN" to "lt",
                    "MAYDAY_AUDIT_LOKI_LABELS" to "a=b",
                    "MAYDAY_AUDIT_SENTINEL_ENDPOINT" to "https://dce",
                    "MAYDAY_AUDIT_SENTINEL_DCR_ID" to "dcr",
                    "MAYDAY_AUDIT_SENTINEL_STREAM" to "Custom-X_CL",
                    "MAYDAY_AUDIT_SENTINEL_TENANT_ID" to "tid",
                    "MAYDAY_AUDIT_SENTINEL_CLIENT_ID" to "scid",
                    "MAYDAY_AUDIT_SENTINEL_CLIENT_SECRET" to "scs",
                    "MAYDAY_AUDIT_SENTINEL_ASSERTION_FILE" to "/sa",
                    "MAYDAY_AUDIT_SENTINEL_AUTHORITY" to "https://login.example",
                    "MAYDAY_OTEL_ENDPOINT" to "http://otel:4318",
                    "MAYDAY_ENVIRONMENT" to "prod",
                    "MAYDAY_OTEL_CAPTURE_CONTENT" to "true",
                    "MAYDAY_OTEL_SAMPLE_AGENT_RUNS" to "false",
                    "MAYDAY_OTEL_BROWSER" to "true",
                ),
            )
        assertEquals(
            MaydayProperties(
                publicUrl = "https://mayday.example.com",
                dataDir = "/var/lib/mayday",
                database = MaydayProperties.Database("postgresql://db:5432/mayday", "u", "p", 40, 5, Duration.ofSeconds(10)),
                secretKey = "k",
                demo = true,
                adminEmails = "a@example.com",
                llm =
                    MaydayProperties.Llm(
                        provider = "anthropic",
                        model = "m",
                        baseUrl = "https://llm",
                        effort = "high",
                        enabled = "true",
                        apiKey = "key",
                        authStyle = "bearer",
                        credential = "oauth2",
                        tokenUrl = "https://token",
                        issuer = "https://issuer",
                        grant = "client_credentials",
                        clientAuth = "basic",
                        clientId = "lc",
                        clientSecret = "ls",
                        assertionFile = "/a",
                        tokenFile = "/t",
                        scope = "s",
                        tokenParams = "audience=g",
                        headers = "x-h=1",
                        fake = "reply",
                        fakeReply = "hi",
                        fakeLatency = Duration.ofMillis(800),
                    ),
                webClientId = "web",
                agentConcurrency = 4,
                telemetry =
                    MaydayProperties.TelemetrySettings(
                        "http://otel:4318",
                        "prod",
                        captureContent = true,
                        sampleAgentRuns = false,
                        browser = true,
                    ),
                groups = MaydayProperties.Groups(true, "^sre-", "-owners", "roles"),
                audit =
                    MaydayProperties.Audit(
                        sinks = "http,loki",
                        reads = false,
                        key = "ak",
                        instance = "i1",
                        capacity = 2048,
                        file = "/audit.log",
                        http = MaydayProperties.Audit.Http("https://siem", "h=1", "cef"),
                        loki = MaydayProperties.Audit.Loki("https://loki", "t", "lu", "lp", "lt", "a=b"),
                        sentinel =
                            MaydayProperties.Audit.Sentinel(
                                "https://dce",
                                "dcr",
                                "Custom-X_CL",
                                "tid",
                                "scid",
                                "scs",
                                "/sa",
                                "https://login.example",
                            ),
                    ),
                paging = MaydayProperties.Paging("https://pager", "ps", "x=1"),
                agents = MaydayProperties.Agents(Duration.ofMinutes(1), Duration.ofMinutes(10)),
                escalation = MaydayProperties.Escalation(Duration.ofSeconds(5)),
            ),
            p,
        )
    }

    @Test
    fun `platform variables fill the LLM key and the Sentinel assertion file, and the MAYDAY variables win`() {
        val platform = mapOf("ANTHROPIC_API_KEY" to "platform-key", "AZURE_FEDERATED_TOKEN_FILE" to "/var/run/azure/token")
        assertEquals("platform-key", props(platform).llm.apiKey)
        assertEquals("/var/run/azure/token", props(platform).audit.sentinel.assertionFile)
        val both = props(platform + mapOf("MAYDAY_LLM_API_KEY" to "mayday-key", "MAYDAY_AUDIT_SENTINEL_ASSERTION_FILE" to "/sa"))
        assertEquals("mayday-key", both.llm.apiKey)
        assertEquals("/sa", both.audit.sentinel.assertionFile)
    }

    @Test
    fun `MAYDAY_PORT moves the default public URL with the HTTP port`() {
        assertEquals("http://localhost:9000", props(mapOf("MAYDAY_PORT" to "9000")).publicUrl)
    }

    @Test
    fun `a value that is missing or not a number stops the start`() {
        assertFailsWith<BindException> { props(mapOf("MAYDAY_SECRET_KEY" to "k"), yaml = false) }
        assertFailsWith<BindException> { props(mapOf("MAYDAY_DATABASE_POOL" to "many")) }
        assertFailsWith<BindException> { props(mapOf("MAYDAY_AGENTS_REAP_INTERVAL" to "soon")) }
    }
}
