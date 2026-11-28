package mayday

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mayday.adapters.auth.Authenticator
import mayday.adapters.auth.OidcClient
import mayday.adapters.auth.OidcSettings
import mayday.adapters.auth.Sessions
import mayday.adapters.credentials.Credentials
import mayday.adapters.dispatch.WebhookDispatcher
import mayday.adapters.llm.LlmProviders
import mayday.adapters.telemetry.OtelTelemetry
import mayday.adapters.memory.MemoryStore
import mayday.adapters.postgres.PgEventBus
import mayday.adapters.postgres.Pool
import mayday.adapters.postgres.PostgresStore
import mayday.agents.AuthStyle
import mayday.agents.ClientAuth
import mayday.agents.CredentialMode
import mayday.agents.LlmApi
import mayday.agents.LlmEnvironment
import mayday.agents.OAuthGrant
import mayday.agents.RESERVED_TOKEN_PARAMS
import mayday.shared.Telemetry
import io.opentelemetry.api.OpenTelemetry
import org.springframework.beans.factory.DisposableBean
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.nio.file.Path
import java.time.Duration
import java.util.logging.Logger

/** A shared deployment (a database or single sign-on) has no MAYDAY_SECRET_KEY. The development key is in the source code. */
class MissingSecretKey : IllegalStateException("Set MAYDAY_SECRET_KEY (32+ random characters). A deployment with a database or single sign-on does not start with the development key.")

/** Dev login signs in any e-mail address without a password. It is only for a single machine. */
class DevLoginOnSharedHost(url: String) : IllegalStateException(
    "MAYDAY_DEV_LOGIN works only when MAYDAY_PUBLIC_URL is a loopback address (localhost, 127.0.0.1, ::1). It is $url. Configure single sign-on (MAYDAY_OIDC_ISSUER).")

internal fun isLoopback(url: String): Boolean {
    val host = runCatching { java.net.URI(url).host }.getOrNull()?.lowercase()?.removeSurrounding("[", "]") ?: return false
    return host == "localhost" || host.endsWith(".localhost") || host == "::1" || host.matches(Regex("""127(\.\d{1,3}){3}"""))
}

/** Bound from application.yaml, which maps the MAYDAY_* environment variables. */
@ConfigurationProperties("mayday")
data class MaydayProperties(
    val publicUrl: String = "http://localhost:8080",
    val dataDir: String = "./data",
    val database: Database = Database(),
    val secretKey: String = "",
    val devLogin: Boolean = false,
    val demo: Boolean = false,
    val demoAlertToken: String = "",
    val adminEmails: String = "",
    val oidc: Oidc = Oidc(),
    val llm: Llm = Llm(),
    val webDir: String = "",
    val sessionHours: Long = 12,
    val maxLiveConnections: Int = 100_000,
    /** Open live streams of one user or token on one replica. Each browser tab holds one. */
    val maxStreamsPerPrincipal: Int = 10,
    /** Proxies whose X-Forwarded-For is trusted (comma-separated addresses or CIDR ranges). */
    val trustedProxies: String = "",
    /** Requests a minute to sign-in and token endpoints from one client address. */
    val authRatePerMinute: Int = 300,
    val agentConcurrency: Int = 16,
    val traceUrlTemplate: String = "",
    val telemetry: TelemetrySettings = TelemetrySettings(),
    val groups: Groups = Groups(),
    val audit: Audit = Audit(),
    val paging: Paging = Paging(),
) {
    /** Delivery of escalation pages. See docs/domains/escalation.md. */
    data class Paging(val webhookUrl: String = "", val webhookSecret: String = "", val webhookHeaders: String = "") {
        fun pager(): mayday.escalation.Pager = webhookUrl.takeIf { it.isNotBlank() }?.let {
            mayday.adapters.paging.WebhookPager(it.trim(), webhookSecret, webhookHeaders.takeIf { h -> h.isNotBlank() }?.let { h -> parsePairs(h, "MAYDAY_PAGING_WEBHOOK_HEADERS") }.orEmpty())
        } ?: mayday.escalation.Pager.none
    }

    /** Audit stream. See docs/domains/audit.md. */
    data class Audit(
        val sinks: String = "stdout",
        val reads: Boolean = true,
        val key: String = "",
        val instance: String = "",
        val capacity: Int = 65_536,
        val file: String = "",
        val http: Http = Http(),
        val loki: Loki = Loki(),
        val sentinel: Sentinel = Sentinel(),
    ) {
        data class Http(val url: String = "", val headers: String = "", val format: String = "json")
        data class Loki(val url: String = "", val tenant: String = "", val user: String = "", val password: String = "", val token: String = "", val labels: String = "")
        data class Sentinel(
            val endpoint: String = "",
            val dcrId: String = "",
            val stream: String = "Custom-MaydayAudit_CL",
            val tenantId: String = "",
            val clientId: String = "",
            val clientSecret: String = "",
            val assertionFile: String = "",
            val authority: String = "https://login.microsoftonline.com",
        )

        fun settings() = mayday.audit.AuditSettings(reads = reads, capacity = capacity.coerceAtLeast(1024),
            instance = instance.trim().ifEmpty { mayday.audit.AuditSettings.defaultInstance() })

        fun sinkConfig() = mayday.adapters.audit.AuditSinkConfig(
            sinks = csv(sinks),
            file = file,
            httpUrl = http.url, httpHeaders = http.headers.takeIf { it.isNotBlank() }?.let { parsePairs(it, "MAYDAY_AUDIT_HTTP_HEADERS") }.orEmpty(),
            httpFormat = http.format,
            lokiUrl = loki.url, lokiTenant = loki.tenant, lokiUser = loki.user, lokiPassword = loki.password, lokiToken = loki.token,
            lokiLabels = loki.labels.takeIf { it.isNotBlank() }?.let { parsePairs(it, "MAYDAY_AUDIT_LOKI_LABELS") }.orEmpty(),
            sentinelEndpoint = sentinel.endpoint, sentinelDcrId = sentinel.dcrId, sentinelStream = sentinel.stream,
            sentinelTenantId = sentinel.tenantId, sentinelClientId = sentinel.clientId, sentinelClientSecret = sentinel.clientSecret,
            sentinelAssertionFile = sentinel.assertionFile, sentinelAuthority = sentinel.authority,
        )
    }

    /** Teams from identity provider groups (sign-in claims and SCIM). See docs/domains/provisioning.md. */
    data class Groups(val autoCreate: Boolean = false, val filter: String = "", val ownerSuffix: String = "")

    data class Database(val url: String = "", val user: String = "", val password: String = "", val pool: Int = 20, val reportPool: Int = 3) {
        val jdbcUrl: String? get() = url.takeIf { it.isNotBlank() }?.let { if (it.startsWith("jdbc:")) it else "jdbc:$it" }
    }

    data class Oidc(
        val issuer: String = "",
        val clientId: String = "",
        val clientSecret: String = "",
        val scopes: String = "openid email profile",
        val audiences: String = "",
        val groupsClaim: String = "groups",
    )

    /** Environment settings of the internal agent. Blank means "not set": the admin UI then decides. */
    data class Llm(
        val provider: String = "",
        val model: String = "",
        val baseUrl: String = "",
        val effort: String = "",
        val enabled: String = "",
        val apiKey: String = "",
        val authStyle: String = "",
        val credential: String = "",
        val tokenUrl: String = "",
        val issuer: String = "",
        val grant: String = "",
        val clientAuth: String = "",
        val clientId: String = "",
        val clientSecret: String = "",
        val assertionFile: String = "",
        val tokenFile: String = "",
        val scope: String = "",
        val tokenParams: String = "",
        val headers: String = "",
        /** Local runs and tests only: "reply" or "budget-exhausted" replaces every LLM provider with [mayday.adapters.llm.FakeLlm]. */
        val fake: String = "",
        val fakeReply: String = "",
        val fakeLatency: java.time.Duration = java.time.Duration.ZERO,
    ) {
        fun fakeLlm(): mayday.adapters.llm.FakeLlm? = mayday.adapters.llm.FakeLlm.mode(fake)?.let {
            mayday.adapters.llm.FakeLlm(it, fakeReply.ifBlank { mayday.adapters.llm.FakeLlm.DEFAULT_REPLY }, fakeLatency)
        }

        fun environment(): LlmEnvironment {
            fun v(s: String) = s.trim().ifEmpty { null }
            fun <E : Enum<E>> enum(name: String, value: String, values: Array<E>): E? = v(value)?.let { raw ->
                values.firstOrNull { it.name.equals(raw.replace('-', '_'), ignoreCase = true) }
                    ?: throw IllegalArgumentException("$name must be one of ${values.joinToString { it.name.lowercase() }}")
            }
            val params = v(tokenParams)?.let { parsePairs(it, "MAYDAY_LLM_TOKEN_PARAMS") }
            params?.keys?.forEach { require(it.lowercase() !in RESERVED_TOKEN_PARAMS) { "MAYDAY_LLM_TOKEN_PARAMS: '$it' is set by Mayday" } }
            return LlmEnvironment(
                provider = v(provider)?.let { LlmApi.of(it).id },
                model = v(model),
                baseUrl = v(baseUrl),
                effort = v(effort),
                enabled = v(enabled)?.toBooleanStrict() ?: (fake.isNotBlank()).takeIf { it },
                apiKey = v(apiKey) ?: FAKE_CREDENTIAL.takeIf { fake.isNotBlank() },
                authStyle = v(authStyle)?.let { AuthStyle.valueOf(it.uppercase().replace('-', '_')) },
                credential = enum("MAYDAY_LLM_CREDENTIAL", credential, CredentialMode.entries.toTypedArray()),
                tokenUrl = v(tokenUrl),
                issuer = v(issuer),
                grant = enum("MAYDAY_LLM_GRANT", grant, OAuthGrant.entries.toTypedArray()),
                clientAuth = enum("MAYDAY_LLM_CLIENT_AUTH", clientAuth, ClientAuth.entries.toTypedArray()),
                clientId = v(clientId),
                clientSecret = v(clientSecret),
                assertionFile = v(assertionFile),
                tokenFile = v(tokenFile),
                scope = v(scope),
                tokenParams = params,
                headers = v(headers)?.let { parsePairs(it, "MAYDAY_LLM_HEADERS") },
            )
        }
    }

    /** OpenTelemetry settings that Spring Boot has no property for. See docs/observability.md. */
    data class TelemetrySettings(
        val endpoint: String = "",
        val environment: String = "",
        val captureContent: Boolean = false,
        val sampleAgentRuns: Boolean = true,
        val browser: Boolean = false,
    )

    val baseUrl: String get() = publicUrl.trimEnd('/')
    val journalDir: Path? get() = dataDir.takeIf { it.isNotBlank() && it != "none" }?.let { Path.of(it) }

    fun appSettings() = AppSettings(
        publicUrl = baseUrl,
        secretKey = secretKey,
        adminEmails = csv(adminEmails).map { it.lowercase() }.toSet(),
        llm = llm.environment(),
        agentConcurrency = agentConcurrency,
        groups = mayday.provisioning.GroupSyncSettings(groups.autoCreate, groups.filter, groups.ownerSuffix),
        audit = audit.settings(),
        auditKey = audit.key,
    )

    companion object {
        /** Placeholder credential with MAYDAY_LLM_FAKE: the fake provider reads no credential. */
        const val FAKE_CREDENTIAL = "fake-llm-no-credential"

        fun csv(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        /** "name=value,name2=value2" */
        fun parsePairs(s: String, variable: String): Map<String, String> = csv(s).associate {
            val i = it.indexOf('=')
            require(i > 0) { "$variable: '$it' must be name=value" }
            it.substring(0, i).trim() to it.substring(i + 1).trim()
        }
    }
}

@SpringBootApplication
@ConfigurationPropertiesScan
class MaydayApplication

fun main(args: Array<String>) {
    if (args.firstOrNull() == "token-proxy") return mayday.sidecar.TokenProxy.main(args.drop(1).toTypedArray())
    if (args.firstOrNull() == "simulator") kotlin.system.exitProcess(mayday.simulator.Simulator.main())
    if (args.firstOrNull() == "demo-data") kotlin.system.exitProcess(DemoData.main())
    if (args.firstOrNull() == "audit-verify") kotlin.system.exitProcess(mayday.audit.AuditVerify.main(args.drop(1).toTypedArray()))
    runApplication<MaydayApplication>(*args)
}

/** Composition root: builds the ports from configuration and the application on top of them. */
@Configuration(proxyBeanMethods = false)
class Wiring {
    private val log = Logger.getLogger("mayday")

    @Bean
    fun telemetry(openTelemetry: OpenTelemetry, props: MaydayProperties): Telemetry = OtelTelemetry(openTelemetry, props.telemetry.captureContent, keepUnrecordedTraceIds = props.telemetry.endpoint.isBlank())

    @Bean(destroyMethod = "")
    fun ports(props: MaydayProperties, telemetry: Telemetry, registry: io.micrometer.core.instrument.MeterRegistry): Ports {
        if (props.secretKey.isEmpty() && (props.database.jdbcUrl != null || props.oidc.issuer.isNotBlank())) throw MissingSecretKey()
        val credentials = Credentials(telemetry = telemetry)
        return (props.database.jdbcUrl?.let { url ->
            // Pool metrics: hikaricp_connections_* (pending = callers waiting for a connection) and the time each borrow holds a connection.
            val hold = io.micrometer.core.instrument.Timer.builder("mayday.db.connection.hold").publishPercentileHistogram()
                .description("Time a caller holds a pooled database connection").register(registry)
            val metrics = com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory(registry)
            val user = props.database.user.ifBlank { null }
            val password = props.database.password.ifBlank { null }
            val pool = Pool.of(url, user, password, props.database.pool, metrics) { hold.record(it, java.util.concurrent.TimeUnit.NANOSECONDS) }
            val reports = Pool.of(url, user, password, props.database.reportPool, metrics, name = "mayday-reports",
                statementTimeout = PostgresStore.REPORT_STATEMENT_TIMEOUT, acquireTimeoutMs = 10_000)
            Ports.postgres(PostgresStore(pool, reports), PgEventBus(pool))
        } ?: Ports.memory(MemoryStore(props.journalDir))).with(
            telemetry = telemetry,
            credentials = credentials,
            llm = props.llm.fakeLlm()?.also { log.warning("MAYDAY_LLM_FAKE=${props.llm.fake}: agents use a fake LLM. Only for local runs and tests.") }
                ?: LlmProviders.withTelemetry(telemetry),
            dispatcher = WebhookDispatcher(telemetry = telemetry),
            audit = props.audit.sinkConfig().build(credentials),
            pager = props.paging.pager(),
        )
    }

    @Bean(destroyMethod = "stop")
    fun app(props: MaydayProperties, ports: Ports): App {
        if (props.secretKey.isEmpty()) log.warning("MAYDAY_SECRET_KEY is not set. Sessions and stored secrets use a development key. Only for a single machine.")
        return App(props.appSettings(), ports).also { runBlocking { it.start() } }
    }

    @Bean
    fun oidc(props: MaydayProperties): OidcClient? = props.oidc.issuer.takeIf { it.isNotBlank() }?.let {
        OidcClient(OidcSettings(it, props.oidc.clientId, props.oidc.clientSecret, props.oidc.scopes,
            "${props.baseUrl}/auth/callback", MaydayProperties.csv(props.oidc.audiences).toSet(), props.oidc.groupsClaim))
    }

    @Bean
    fun sessions(props: MaydayProperties, app: App) =
        Sessions(app.signer, Duration.ofHours(props.sessionHours), props.baseUrl.startsWith("https"))

    @Bean
    fun authenticator(props: MaydayProperties, app: App, oidc: OidcClient?, sessions: Sessions) =
        Authenticator(app.identity, oidc, sessions, props.devLogin.also { if (it && !isLoopback(props.baseUrl)) throw DevLoginOnSharedHost(props.baseUrl) },
            props.baseUrl, app.audit)

    @Bean
    fun startup(props: MaydayProperties, app: App, oidc: OidcClient?) = ApplicationRunner {
        if (props.demo) runBlocking {
            // Compose runs the demo-data command first, so Mayday finds data and writes nothing. On PostgreSQL the load test (load/run.sh)
            // relies on this seed, so it keeps the dataset without the story; the in-memory store (make demo) gets the full story.
            if (app.ports.incidents.list(mayday.incidents.IncidentFilter(), null, 1).items.isEmpty()) Demo.seed(app, story = props.database.jdbcUrl == null)
            if (props.demoAlertToken.isNotBlank() && !Demo.alertToken(app, props.demoAlertToken))
                log.warning("MAYDAY_DEMO_ALERT_TOKEN is not used: it must start with mdy_ and have 24+ characters, and the demo administrator must exist.")
        } else if (props.demoAlertToken.isNotBlank()) log.warning("MAYDAY_DEMO_ALERT_TOKEN is not used: it works only with MAYDAY_DEMO=true.")
        val storage = when {
            props.database.jdbcUrl != null -> "PostgreSQL"
            props.journalDir != null -> "journal in ${props.journalDir}"
            else -> "memory only"
        }
        log.info("Mayday $VERSION is ready ($storage). Open ${props.baseUrl}")
        if (oidc == null && !props.devLogin) log.warning("No sign-in method is configured. Set MAYDAY_OIDC_ISSUER, or MAYDAY_DEV_LOGIN=true on a single machine.")
    }

    /** Marks agent runs that stopped reporting as failed. */
    @Bean
    fun reaper(app: App) = object : DisposableBean {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        init {
            scope.launch {
                while (isActive) {
                    delay(Duration.ofMinutes(5).toMillis())
                    runCatching { app.agents.reapStale(Duration.ofMinutes(30)) }
                }
            }
        }

        override fun destroy() = scope.cancel()
    }

    /** Pages the next level of escalations that nobody acknowledged in time. */
    @Bean
    fun escalationTicker(app: App) = object : DisposableBean {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        init {
            scope.launch {
                while (isActive) {
                    delay(Duration.ofSeconds(15).toMillis())
                    runCatching { while (app.escalation.tick() >= 500) Unit }
                }
            }
        }

        override fun destroy() = scope.cancel()
    }
}
