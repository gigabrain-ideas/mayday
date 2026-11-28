package mayday.shared

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64

object InstantSerializer : KSerializer<Instant> {
    override val descriptor = PrimitiveSerialDescriptor("Instant", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

typealias Ts = @Serializable(InstantSerializer::class) Instant

val JSON = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

private val random = SecureRandom()
private val b64 = Base64.getUrlEncoder().withoutPadding()

object Ids {
    fun new(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        val ts = System.currentTimeMillis()
        for (i in 0 until 6) bytes[i] = (ts shr (40 - 8 * i)).toByte()
        return Crypto.hex(bytes)
    }

    fun secret(bytes: Int = 32): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return b64.encodeToString(b)
    }
}

fun interface Clock {
    fun now(): Instant

    companion object {
        val system = Clock { Instant.now() }
    }
}

@Serializable
enum class Severity(val rank: Int) {
    SEV1(1), SEV2(2), SEV3(3), SEV4(4), SEV5(5);

    fun atLeast(min: Severity) = rank <= min.rank
}

@Serializable
enum class ActorKind { USER, AGENT, SYSTEM }

@Serializable
data class Actor(
    val kind: ActorKind,
    val id: String,
    val name: String,
    val onBehalfOf: String? = null,
) {
    /** An agent with no person behind it. It may act, but its acknowledgement keeps a human in the loop: paging goes on. */
    val automated: Boolean get() = kind == ActorKind.AGENT && onBehalfOf == null

    companion object {
        val system = Actor(ActorKind.SYSTEM, "system", "Mayday")
    }
}

open class DomainException(val code: String, message: String) : RuntimeException(message)
class NotFound(what: String) : DomainException("not_found", "$what not found")
class Forbidden(message: String = "You do not have permission for this action") : DomainException("forbidden", message)
class Invalid(message: String) : DomainException("invalid", message)
class Conflict(message: String) : DomainException("conflict", message)
class Unauthenticated(message: String = "Authentication required") : DomainException("unauthenticated", message)
class Unavailable(message: String) : DomainException("unavailable", message)
class ResourceExhausted(message: String) : DomainException("resource_exhausted", message)

/**
 * Work that must go through when the service is overloaded: alert intake and paging. Storage adapters keep a reserve of
 * connections for it, so reads cannot starve it. Mark it with `withContext(CriticalWork)`.
 */
object CriticalWork : kotlin.coroutines.CoroutineContext.Element {
    object Key : kotlin.coroutines.CoroutineContext.Key<CriticalWork>
    override val key: kotlin.coroutines.CoroutineContext.Key<*> get() = Key
}

@Serializable
data class Page<T>(val items: List<T>, val nextCursor: String? = null)

@Serializable
data class DomainEvent(
    val type: String,
    val subjectId: String,
    val at: Ts,
    val teamIds: List<String> = emptyList(),
    val data: Map<String, String> = emptyMap(),
    /** The changed row as list pages show it ([listItem]), so clients patch their lists instead of reloading them. */
    val item: Map<String, String> = emptyMap(),
    /** W3C traceparent of the span that published the event. Consumers (other replicas, browsers) continue that trace. */
    val traceparent: String = "",
)

/**
 * The fields of a row that a list shows, for [DomainEvent.item]. Only allow-listed fields: never free text beyond the title
 * (no description, labels, annotations). Titles are cut to [ITEM_TITLE_CHARS]; above [ITEM_MAX_BYTES] the item is left out and
 * clients reload, as they did before.
 */
fun listItem(vararg fields: Pair<String, String?>): Map<String, String> {
    val m = fields.mapNotNull { (k, v) -> v?.let { k to if (k == "title") it.take(ITEM_TITLE_CHARS) else it } }.toMap()
    return if (m.entries.sumOf { it.key.length + it.value.toByteArray(Charsets.UTF_8).size } > ITEM_MAX_BYTES) emptyMap() else m
}

const val ITEM_TITLE_CHARS = 200
const val ITEM_MAX_BYTES = 1024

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

/** Stamps each published event with the current span, so the work that the event causes joins the same trace. */
class TracedEventBus(private val delegate: EventBus, private val telemetry: Telemetry) : EventBus by delegate {
    override suspend fun publish(event: DomainEvent) {
        val parent = if (event.traceparent.isEmpty()) telemetry.propagationHeaders()["traceparent"].orEmpty() else event.traceparent
        delegate.publish(if (parent == event.traceparent) event else event.copy(traceparent = parent))
    }
}

class InProcessEventBus : EventBus {
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(DomainEvent) -> Unit>()

    override suspend fun publish(event: DomainEvent) = deliver(event)

    fun deliver(event: DomainEvent) {
        for (l in listeners) runCatching { l(event) }
    }

    override fun subscribe(listener: (DomainEvent) -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }
}
