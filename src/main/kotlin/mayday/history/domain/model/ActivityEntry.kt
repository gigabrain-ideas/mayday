package mayday.history.domain.model

import mayday.shared.domain.model.Actor
import java.time.Instant
import java.util.UUID

/** One action on an alert or an incident, by a person, an agent or Mayday. History is never changed or deleted. */
data class ActivityEntry(
    val id: UUID,
    val subject: Subject,
    val at: Instant,
    val kind: ActivityKind,
    val actor: Actor,
    val text: String,
    val data: Map<String, String> = emptyMap(),
)
