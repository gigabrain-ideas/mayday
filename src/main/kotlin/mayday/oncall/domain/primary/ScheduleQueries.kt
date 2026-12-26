package mayday.oncall.domain.primary

import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverrideView
import java.time.Instant
import java.util.UUID

/** Reads of schedules and overrides. They carry no domain rule, so they go straight to storage. */
interface ScheduleQueries {
    /** The schedules of the team, or of all teams. */
    suspend fun schedules(teamId: UUID?): List<Schedule>

    suspend fun schedule(id: UUID): Schedule

    /** At most 93 days. */
    suspend fun overrides(
        scheduleId: UUID,
        from: Instant,
        to: Instant,
    ): List<ScheduleOverrideView>
}
