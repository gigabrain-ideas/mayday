package mayday.history.domain.primary

import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import java.time.Instant

/** The history of an alert or an incident, for people and agents. */
interface History {
    /** Oldest first. Needs read access to the subject. */
    suspend fun list(subject: Subject): List<ActivityEntry>

    /** Records what the caller did: only [ActivityKind.reported] kinds. Needs write access to the subject. */
    suspend fun report(
        subject: Subject,
        kind: ActivityKind,
        text: String,
        data: Map<String, String> = emptyMap(),
        at: Instant? = null,
    ): ActivityEntry
}
