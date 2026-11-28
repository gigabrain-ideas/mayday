package mayday.adapters.grpc

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.convert.DurationUnit
import java.time.Duration
import java.time.temporal.ChronoUnit

/**
 * Settings of the gRPC API (native gRPC and gRPC-Web for the web interface). Spring Boot binds them from `mayday.*`
 * and from the matching environment variables (`MAYDAY_MAX_LIVE_CONNECTIONS` for `mayday.max-live-connections`).
 * The gRPC server itself (port, keepalive, connection age, TLS) uses the Spring gRPC properties `spring.grpc.server.*`.
 */
@ConfigurationProperties("mayday")
data class GrpcApiProperties(
    /** Live event streams (EventService.Subscribe) per instance. Above it, Subscribe returns UNAVAILABLE. */
    val maxLiveConnections: Int = 100_000,
    /** Live event streams of one user or token per instance. Each browser tab holds one. Above it, RESOURCE_EXHAUSTED. */
    val maxStreamsPerPrincipal: Int = 10,
    /** Interval of the `ping` event on each live stream. Each ping checks the credentials again. Keep it below the HTTP idle timeout. A number without a unit is seconds. */
    @DurationUnit(ChronoUnit.SECONDS)
    val livePingInterval: Duration = Duration.ofSeconds(25),
    /** Link from an agent run to its trace; `{traceId}` is replaced. Blank: the interface shows the trace ID. */
    val traceUrlTemplate: String = "",
) {
    init {
        require(maxLiveConnections > 0) { "mayday.max-live-connections must be greater than 0" }
        require(maxStreamsPerPrincipal > 0) { "mayday.max-streams-per-principal must be greater than 0" }
        require(livePingInterval.isPositive) { "mayday.live-ping-interval must be greater than 0" }
    }
}
