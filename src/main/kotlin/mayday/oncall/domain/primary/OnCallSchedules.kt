package mayday.oncall.domain.primary

import mayday.oncall.domain.model.OnCall
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ScheduleOverrideView
import mayday.oncall.domain.model.SchedulePeriod
import mayday.oncall.domain.model.SchedulePermissions
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.Team
import java.time.Instant
import java.util.UUID

/** On-call schedules, overrides, schedule periods and who is on call. */
interface OnCallSchedules {
    suspend fun create(input: ScheduleInput): Schedule

    suspend fun update(
        id: UUID,
        input: ScheduleInput,
        expectedVersion: Long?,
    ): Schedule

    suspend fun delete(id: UUID)

    /** Team owners plug in any team member. Team members plug in only themselves. */
    suspend fun createOverride(input: OverrideInput): ScheduleOverrideView

    suspend fun deleteOverride(id: UUID)

    /** What the caller can do with each schedule, by schedule id. */
    suspend fun permissions(schedules: List<Schedule>): Map<UUID, SchedulePermissions>

    /** The ids of the [overrides] that the caller can remove. */
    suspend fun removable(overrides: List<ScheduleOverrideView>): Set<UUID>

    /** The resolved periods: at most 93 days. */
    suspend fun periods(
        scheduleId: UUID,
        from: Instant,
        to: Instant,
    ): List<SchedulePeriod>

    /** Who is on call at [at] for each schedule of the teams. No teams means all teams. */
    suspend fun onCall(
        teamIds: List<UUID>,
        at: Instant?,
    ): List<OnCall>

    /** The person on call for the schedule at [at], or null. No access check: for other bounded contexts. */
    suspend fun onCallFor(
        scheduleId: UUID,
        at: Instant,
    ): UUID?

    suspend fun exists(scheduleId: UUID): Boolean
}
