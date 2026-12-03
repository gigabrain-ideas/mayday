package mayday.shared.domain.secondary

import mayday.shared.domain.model.DomainEvent

interface EventPublisher {
    suspend fun publish(event: DomainEvent)
}

interface EventBus : EventPublisher {
    fun subscribe(listener: (DomainEvent) -> Unit): AutoCloseable

    companion object {
        /** Events from other replicas may be lost (a connection drop): every cache that events keep fresh reloads. */
        const val RESYNC = "events.resync"
    }
}
