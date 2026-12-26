package mayday.shared.infrastructure.telemetry

/** The OTLP URL of one signal. OTLP/HTTP adds `/v1/<signal>` to the endpoint, OTLP/gRPC uses the endpoint as is. */
fun otlpSignalUrl(
    endpoint: String,
    http: Boolean,
    signal: String,
): String {
    val base = endpoint.trim().trimEnd('/')
    return if (!http || base.endsWith("/v1/$signal")) base else "$base/v1/$signal"
}
