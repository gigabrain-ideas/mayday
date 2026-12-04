package mayday.history.domain.secondary

import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.Subject

interface ActivityRepository {
    suspend fun append(entry: ActivityEntry)

    /** Oldest first. */
    suspend fun list(subject: Subject): List<ActivityEntry>
}
