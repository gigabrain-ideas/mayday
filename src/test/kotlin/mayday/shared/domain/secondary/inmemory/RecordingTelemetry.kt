package mayday.shared.domain.secondary.inmemory

import mayday.shared.domain.secondary.SpanKind
import mayday.shared.domain.secondary.SpanScope
import mayday.shared.domain.secondary.Telemetry
import java.util.concurrent.ConcurrentLinkedQueue

class RecordingTelemetry : Telemetry {
    data class Span(
        val name: String,
        val kind: SpanKind,
        val attributes: MutableMap<String, Any?>,
        var failure: String? = null,
    )

    val spans = ConcurrentLinkedQueue<Span>()

    override suspend fun <T> span(
        name: String,
        attributes: Map<String, Any?>,
        kind: SpanKind,
        block: suspend (SpanScope) -> T,
    ): T {
        val span = Span(name, kind, attributes.toMutableMap()).also { spans += it }
        return block(
            object : SpanScope {
                override val traceId = "trace"

                override fun set(
                    key: String,
                    value: Any?,
                ) {
                    span.attributes[key] = value
                }

                override fun event(
                    name: String,
                    attributes: Map<String, Any?>,
                ) = Unit

                override fun fail(
                    message: String,
                    error: Throwable?,
                ) {
                    span.failure = message
                }
            },
        )
    }

    override fun propagationHeaders(): Map<String, String> = emptyMap()
}
