package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.EntryKind
import mayday.incidents.domain.model.TimelineEntry
import mayday.shared.infrastructure.json.Ts

@Serializable
data class TimelineEntryDocument(
    val id: String,
    val incidentId: String,
    val at: Ts,
    val kind: EntryKind,
    val actor: ActorDocument,
    val text: String,
    val data: Map<String, String> = emptyMap(),
)

fun TimelineEntry.toDocument() = TimelineEntryDocument(
    id = id, incidentId = incidentId, at = at, kind = kind, actor = actor.toDocument(), text = text, data = data,
)

fun TimelineEntryDocument.toDomain() = TimelineEntry(
    id = id, incidentId = incidentId, at = at, kind = kind, actor = actor.toDomain(), text = text, data = data,
)
