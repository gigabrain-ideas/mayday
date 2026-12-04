package mayday.oncall.domain.secondary

import mayday.oncall.domain.model.ScheduleOverride
import java.time.Instant

interface OverrideRepository {
    suspend fun get(id: String): ScheduleOverride?

    suspend fun save(override: ScheduleOverride)

    suspend fun delete(id: String)

    /** Overrides of the schedule that overlap [from, to), in creation order. */
    suspend fun overlapping(
        scheduleId: String,
        from: Instant,
        to: Instant,
    ): List<ScheduleOverride>

    /** Overrides of the user in the team that end after [after]. */
    suspend fun endingAfter(
        teamId: String,
        userId: String,
        after: Instant,
    ): List<ScheduleOverride>

    suspend fun deleteBySchedule(scheduleId: String)
}
