package mayday.shared.domain.services

import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.secondary.EventBus
import mayday.shared.domain.secondary.Telemetry

/** Stamps each published event with the current span, so the work that the event causes joins the same trace. */
class TracedEventBus(
    private val delegate: EventBus,
    private val telemetry: Telemetry,
) : EventBus by delegate,
    AutoCloseable {
    override fun close() {
        (delegate as? AutoCloseable)?.close()
    }

    override suspend fun publish(event: DomainEvent) {
        val parent = event.traceparent.ifEmpty { telemetry.propagationHeaders()["traceparent"].orEmpty() }
        delegate.publish(if (parent == event.traceparent) event else event.copy(traceparent = parent))
    }
}
