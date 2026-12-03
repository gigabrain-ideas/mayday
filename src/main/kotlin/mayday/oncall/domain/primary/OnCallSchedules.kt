package mayday.oncall.domain.primary

import mayday.directory.domain.model.Team
import mayday.identity.domain.model.Principal
import java.time.Instant
import mayday.oncall.domain.model.OnCall
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.Shift

/** On-call schedules, overrides, shifts and who is on call. */
interface OnCallSchedules {
    suspend fun schedules(by: Principal, teamId: String?): List<Schedule>

    suspend fun schedule(by: Principal, id: String): Schedule

    suspend fun create(by: Principal, input: ScheduleInput): Schedule

    suspend fun update(by: Principal, id: String, input: ScheduleInput, expectedVersion: Long?): Schedule

    suspend fun delete(by: Principal, id: String)

    /** Team owners plug in any team member. Team members plug in only themselves. */
    suspend fun createOverride(by: Principal, input: OverrideInput): ScheduleOverride

    suspend fun deleteOverride(by: Principal, id: String)

    suspend fun overrides(by: Principal, scheduleId: String, from: Instant, to: Instant): List<ScheduleOverride>

    suspend fun shifts(by: Principal, scheduleId: String, from: Instant, to: Instant): List<Shift>

    /** Who is on call at [at] for each schedule of the teams. No teams means all teams. */
    suspend fun onCall(by: Principal, teamIds: List<String>, at: Instant?): List<OnCall>

    /** The person on call for the schedule at [at], or null. No access check: for other bounded contexts. */
    suspend fun onCallFor(scheduleId: String, at: Instant): String?

    suspend fun exists(scheduleId: String): Boolean
}
