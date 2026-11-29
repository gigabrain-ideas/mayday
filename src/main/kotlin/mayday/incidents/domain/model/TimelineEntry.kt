package mayday.incidents.domain.model

import java.time.Instant
import mayday.shared.domain.model.Actor

data class TimelineEntry(
    val id: String,
    val incidentId: String,
    val at: Instant,
    val kind: EntryKind,
    val actor: Actor,
    val text: String,
    val data: Map<String, String> = emptyMap(),
)
