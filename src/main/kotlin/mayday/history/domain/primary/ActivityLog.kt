package mayday.history.domain.primary

import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.shared.domain.model.Actor
import java.time.Instant
import java.util.UUID

/** The recording port of the domain services. Each entry also goes to the organization audit log. */
interface ActivityLog {
    suspend fun append(
        subject: Subject,
        kind: ActivityKind,
        actor: Actor,
        text: String,
        data: Map<String, String> = emptyMap(),
        teams: List<UUID> = emptyList(),
        at: Instant? = null,
    ): ActivityEntry

    /**
     * [append] for text that a caller writes: the text is required, text and data have a maximum length, and an entry dated in the
     * future gets the time it arrives.
     */
    suspend fun appendWritten(
        subject: Subject,
        kind: ActivityKind,
        actor: Actor,
        text: String,
        data: Map<String, String> = emptyMap(),
        teams: List<UUID> = emptyList(),
        at: Instant? = null,
    ): ActivityEntry
}
