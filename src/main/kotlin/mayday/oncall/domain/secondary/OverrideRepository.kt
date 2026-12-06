package mayday.oncall.domain.secondary

import mayday.oncall.domain.model.ScheduleOverride
import java.time.Instant
import java.util.UUID

interface OverrideRepository {
    suspend fun get(id: UUID): ScheduleOverride?

    suspend fun save(override: ScheduleOverride)

    suspend fun delete(id: UUID)

    /** Overrides of the schedule that overlap [from, to), in creation order. */
    suspend fun overlapping(
        scheduleId: UUID,
        from: Instant,
        to: Instant,
    ): List<ScheduleOverride>

    /** Overrides of the user in the team that end after [after]. */
    suspend fun endingAfter(
        teamId: UUID,
        userId: UUID,
        after: Instant,
    ): List<ScheduleOverride>

    suspend fun deleteBySchedule(scheduleId: UUID)
}
