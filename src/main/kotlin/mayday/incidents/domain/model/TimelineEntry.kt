package mayday.incidents.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ts

@Serializable
data class TimelineEntry(
    val id: String,
    val incidentId: String,
    val at: Ts,
    val kind: EntryKind,
    val actor: Actor,
    val text: String,
    val data: Map<String, String> = emptyMap(),
)
