package mayday.shared.domain.model

import java.time.Instant
import java.util.UUID

data class DomainEvent(
    val type: String,
    /** The alert, incident, run or other record that changed. Setting events name no record. */
    val subjectId: UUID?,
    val at: Instant,
    val teamIds: List<UUID> = emptyList(),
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
