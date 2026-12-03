package mayday.shared.domain.secondary.inmemory

import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.secondary.EventBus
import java.util.concurrent.CopyOnWriteArrayList

class InProcessEventBus : EventBus {
    private val listeners = CopyOnWriteArrayList<(DomainEvent) -> Unit>()

    override suspend fun publish(event: DomainEvent) = deliver(event)

    fun deliver(event: DomainEvent) {
        for (l in listeners) runCatching { l(event) }
    }

    override fun subscribe(listener: (DomainEvent) -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }
}
