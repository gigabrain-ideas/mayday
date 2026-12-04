package mayday.shared.infrastructure.telemetry

import ch.qos.logback.classic.LoggerContext
import io.opentelemetry.api.GlobalOpenTelemetry
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.context.Context
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender
import io.opentelemetry.sdk.resources.Resource
import io.opentelemetry.sdk.trace.data.LinkData
import io.opentelemetry.sdk.trace.samplers.Sampler
import io.opentelemetry.sdk.trace.samplers.SamplingResult
import mayday.MaydayProperties
import mayday.VERSION
import mayday.shared.domain.secondary.Telemetry
import mayday.shared.domain.services.otlpSignalUrl
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.InitializingBean
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.micrometer.metrics.autoconfigure.export.otlp.OtlpMetricsConnectionDetails
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.SdkTracerProviderBuilderCustomizer
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.OtlpTracingConnectionDetails
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.Transport
import org.springframework.boot.opentelemetry.autoconfigure.logging.otlp.OtlpLoggingConnectionDetails
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.logging.Logger
import org.springframework.boot.opentelemetry.autoconfigure.logging.otlp.Transport as LoggingTransport

/**
 * Parent-based ratio sampling. A root span of an agent run is always sampled when [agentRuns] is true:
 * agent runs are few and operators need each of them during an incident.
 */
class MaydaySampler(
    ratio: Double,
    private val agentRuns: Boolean,
) : Sampler {
    private val delegate = Sampler.parentBased(Sampler.traceIdRatioBased(ratio.coerceIn(0.0, 1.0)))

    override fun shouldSample(
        parent: Context,
        traceId: String,
        name: String,
        kind: SpanKind,
        attributes: Attributes,
        links: List<LinkData>,
    ): SamplingResult {
        if (agentRuns && !Span.fromContext(parent).spanContext.isValid &&
            (name.startsWith("invoke_agent") || name.startsWith("agent.dispatch"))
        ) {
            return SamplingResult.recordAndSample()
        }
        return delegate.shouldSample(parent, traceId, name, kind, attributes, links)
    }

    override fun getDescription() = "MaydaySampler{agentRuns=$agentRuns,${delegate.description}}"
}

/** OpenTelemetry settings on top of Spring Boot's auto-configuration. See docs/observability.md. */
@Configuration(proxyBeanMethods = false)
class TelemetryConfiguration {
    @Bean
    fun telemetry(
        openTelemetry: OpenTelemetry,
        props: MaydayProperties,
    ): Telemetry = OtelTelemetry(openTelemetry, props.telemetry.captureContent, keepUnrecordedTraceIds = props.telemetry.endpoint.isBlank())

    @Bean
    fun maydayTracerProvider(
        @Value("\${management.tracing.sampling.probability:1.0}") ratio: Double,
        @Value("\${mayday.telemetry.sample-agent-runs:true}") agentRuns: Boolean,
        @Value("\${mayday.telemetry.environment:}") environment: String,
        exporters: org.springframework.beans.factory.ObjectProvider<io.opentelemetry.sdk.trace.export.SpanExporter>,
    ) = SdkTracerProviderBuilderCustomizer { builder ->
        val attrs = Attributes.builder().put(AttributeKey.stringKey("service.version"), VERSION)
        if (environment.isNotBlank()) attrs.put(AttributeKey.stringKey("deployment.environment"), environment.trim())
        builder.addResource(Resource.create(attrs.build()))
        // With no exporter (no MAYDAY_OTEL_ENDPOINT), recorded spans go nowhere: spans stay non-recording. They still carry valid
        // trace IDs, so audit records and agent runs keep theirs, and calls pass them on.
        builder.setSampler(if (exporters.stream().findAny().isPresent) MaydaySampler(ratio, agentRuns) else Sampler.alwaysOff())
    }

    /** Libraries that use the global instance (for example the Anthropic SDK) share the SDK and its exporters. */
    @Bean
    fun globalOpenTelemetry(openTelemetry: OpenTelemetry) =
        InitializingBean {
            runCatching { GlobalOpenTelemetry.set(openTelemetry) }
                .onFailure { Logger.getLogger("mayday.telemetry").fine("GlobalOpenTelemetry is set already: ${it.message}") }
        }

    /** MAYDAY_OTEL_ENDPOINT is the OTLP base URL; it has priority over OTEL_EXPORTER_OTLP_ENDPOINT. */
    @Bean
    @ConditionalOnExpression("!'\${mayday.telemetry.endpoint:}'.isBlank()")
    fun maydayOtlpTracing(
        @Value("\${mayday.telemetry.endpoint}") endpoint: String,
    ) = object : OtlpTracingConnectionDetails {
        override fun getUrl(transport: Transport) = otlpSignalUrl(endpoint, transport == Transport.HTTP, "traces")
    }

    @Bean
    @ConditionalOnExpression("!'\${mayday.telemetry.endpoint:}'.isBlank()")
    fun maydayOtlpMetrics(
        @Value("\${mayday.telemetry.endpoint}") endpoint: String,
    ) = object : OtlpMetricsConnectionDetails {
        override fun getUrl() = otlpSignalUrl(endpoint, true, "metrics")
    }

    @Bean
    @ConditionalOnExpression("!'\${mayday.telemetry.endpoint:}'.isBlank()")
    fun maydayOtlpLogging(
        @Value("\${mayday.telemetry.endpoint}") endpoint: String,
    ) = object : OtlpLoggingConnectionDetails {
        override fun getUrl(transport: LoggingTransport) = otlpSignalUrl(endpoint, transport == LoggingTransport.HTTP, "logs")
    }

    /** Sends the log records of Logback to the OpenTelemetry SDK, which exports them with the trace id of the current span. */
    @Bean
    @ConditionalOnExpression("!'\${mayday.telemetry.endpoint:}'.isBlank()")
    fun logExport(openTelemetry: OpenTelemetry) =
        InitializingBean {
            val context = LoggerFactory.getILoggerFactory() as? LoggerContext ?: return@InitializingBean
            val root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
            if (root.getAppender(LOG_APPENDER) == null) {
                root.addAppender(
                    OpenTelemetryAppender().apply {
                        this.context = context
                        name = LOG_APPENDER
                        start()
                    },
                )
            }
            OpenTelemetryAppender.install(openTelemetry)
        }

    /** Probes, metric scrapes and the browser trace relay make no spans: they run every few seconds and tell nothing about requests. */
    @Bean
    fun quietPaths() =
        io.micrometer.observation.ObservationPredicate { _, ctx ->
            val path = (ctx as? org.springframework.http.server.observation.ServerRequestObservationContext)?.carrier?.requestURI
            path == null || QUIET_PATHS.none { path == it || path.startsWith("$it/") }
        }

    companion object {
        val QUIET_PATHS = listOf("/metrics", "/healthz", "/livez", "/readyz", "/telemetry")
        private const val LOG_APPENDER = "OTEL"
    }
}
