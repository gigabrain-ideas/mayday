package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.EntryKind
import mayday.incidents.domain.model.TimelineEntry

@Serializable
data class TimelineEntryJson(
    val id: String,
    val incidentId: String,
    val at: Ts,
    val kind: EntryKind,
    val actor: ActorJson,
    val text: String,
    val data: Map<String, String> = emptyMap(),
)

fun TimelineEntry.toJson() = TimelineEntryJson(
    id = id, incidentId = incidentId, at = at, kind = kind, actor = actor.toJson(), text = text, data = data,
)
