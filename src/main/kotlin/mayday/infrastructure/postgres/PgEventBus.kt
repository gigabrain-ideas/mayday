package mayday.infrastructure.postgres

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mayday.shared.domain.model.DomainEvent
import mayday.shared.ports.secondary.EventBus
import mayday.shared.domain.model.Ids
import mayday.infrastructure.memory.InProcessEventBus
import mayday.infrastructure.json.JSON
import org.postgresql.PGConnection
import java.util.logging.Logger

/**
 * Fans out domain events to all replicas with LISTEN/NOTIFY, so live updates work behind a load balancer.
 * NOTIFY reaches only open connections, so after each (re)connect subscribers get [EventBus.RESYNC]. An event the other replicas
 * cannot get (too large, or every notify attempt failed) also becomes a resync for them.
 */
class PgEventBus(private val pool: Pool) : EventBus, AutoCloseable {
    private val log = Logger.getLogger("mayday.events")
    private val local = InProcessEventBus()
    private val origin = Ids.new()
    @Volatile private var running = true
    private val thread = Thread.ofVirtual().name("pg-listen").start { listen() }

    /** A notify failed after its retries: the next successful notify first tells the other replicas to resync. */
    @Volatile private var lost = false

    override suspend fun publish(event: DomainEvent) {
        local.publish(event)
        var payload = payload(event)
        // NOTIFY payloads are limited to 8000 bytes. The other replicas get a resync instead of nothing.
        if (payload.toByteArray(Charsets.UTF_8).size > MAX_PAYLOAD_BYTES) payload = payload(DomainEvent(EventBus.RESYNC, "", event.at))
        if (lost && notify(payload(DomainEvent(EventBus.RESYNC, "", event.at)))) lost = false
        if (!notify(payload)) lost = true
    }

    private fun payload(event: DomainEvent) = JSON.encodeToString(JsonObject.serializer(), buildJsonObject {
        put("o", origin); put("e", JSON.encodeToJsonElement(DomainEventMessage.serializer(), event.toMessage()))
    })

    private suspend fun notify(payload: String): Boolean {
        repeat(NOTIFY_ATTEMPTS) { attempt ->
            try {
                pool.withConnection { c -> c.prepareStatement("select pg_notify('mayday_events', ?)").use { it.setString(1, payload); it.execute() } }
                return true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt == NOTIFY_ATTEMPTS - 1) log.warning("notify failed after $NOTIFY_ATTEMPTS attempts; other replicas resync later: ${e.message}")
                else kotlinx.coroutines.delay(50L + kotlin.random.Random.nextLong(100L shl attempt))
            }
        }
        return false
    }

    override fun subscribe(listener: (DomainEvent) -> Unit) = local.subscribe(listener)

    private fun listen() {
        while (running) {
            try {
                pool.open().use { c ->
                    c.createStatement().use { it.execute("listen mayday_events") }
                    local.deliver(DomainEvent(EventBus.RESYNC, "", java.time.Instant.now()))
                    val pg = c.unwrap(PGConnection::class.java)
                    while (running) {
                        // A quiet connection may be dead without an error (half-open TCP): a query proves it; the socket timeout ends a hang.
                        val notes = pg.getNotifications(10_000)
                        if (notes.isNullOrEmpty()) c.createStatement().use { it.execute("select 1") }
                        notes?.forEach { n ->
                            val o = runCatching { JSON.parseToJsonElement(n.parameter).jsonObject }.getOrNull() ?: return@forEach
                            if (o["o"]?.jsonPrimitive?.content == origin) return@forEach
                            local.deliver(JSON.decodeFromJsonElement(DomainEventMessage.serializer(), o["e"]!!).toDomain())
                        }
                    }
                }
            } catch (e: Exception) {
                if (running) { log.warning("listen connection lost: ${e.message}"); Thread.sleep(2000) }
            }
        }
    }

    override fun close() { running = false; thread.interrupt() }

    companion object {
        const val MAX_PAYLOAD_BYTES = 7900
        private const val NOTIFY_ATTEMPTS = 3
    }
}
