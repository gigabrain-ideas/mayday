package mayday.adapters.telemetry

import io.micrometer.context.ContextSnapshotFactory
import io.opentelemetry.context.Context
import io.opentelemetry.extension.kotlin.asContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.reactor.ReactorContext
import kotlinx.coroutines.withContext
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.server.CoWebFilter
import org.springframework.web.server.CoWebFilterChain
import org.springframework.web.server.ServerWebExchange

/**
 * Makes the HTTP server span the OpenTelemetry context of the request coroutine. Spring keeps the span in the Reactor
 * context; a suspend handler that resumes on another thread (for example after a database call on the IO dispatcher)
 * would otherwise lose it, and its domain spans would start new traces.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class ServerSpanContext : CoWebFilter() {
    private val snapshots = ContextSnapshotFactory.builder().build()

    override suspend fun filter(exchange: ServerWebExchange, chain: CoWebFilterChain) {
        val reactor = currentCoroutineContext()[ReactorContext]?.context ?: return chain.filter(exchange)
        val otel = snapshots.captureFrom(reactor).setThreadLocals().use { Context.current() }
        withContext(otel.asContextElement()) { chain.filter(exchange) }
    }
}
