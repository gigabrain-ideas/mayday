package mayday.oncall.domain.primary

import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import java.time.Instant

/** Reads of schedules and overrides. They carry no domain rule, so they go straight to storage. */
interface ScheduleQueries {
    /** The schedules of the team (id or slug), or of all teams. */
    suspend fun schedules(teamId: String?): List<Schedule>

    suspend fun schedule(id: String): Schedule

    /** At most 93 days. */
    suspend fun overrides(
        scheduleId: String,
        from: Instant,
        to: Instant,
    ): List<ScheduleOverride>
}
