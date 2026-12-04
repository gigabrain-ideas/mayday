package mayday.oncall.domain.services

import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.primary.ScheduleQueries
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.services.CanRead
import mayday.shared.domain.model.NotFound
import org.springframework.stereotype.Service
import java.time.Instant

@Service
class ScheduleQueryService(
    private val schedules: ScheduleRepository,
    private val overrides: OverrideRepository,
    private val directory: Organization,
) : ScheduleQueries {
    @CanRead
    override suspend fun schedules(teamId: String?): List<Schedule> {
        val list = if (teamId.isNullOrBlank()) schedules.list() else schedules.byTeam(directory.team(teamId).id)
        return list.sortedWith(compareBy({ it.teamIds.first() }, { it.name.lowercase() }))
    }

    @CanRead
    override suspend fun schedule(id: String): Schedule = schedules.get(id) ?: throw NotFound("Schedule")

    @CanRead
    override suspend fun overrides(
        scheduleId: String,
        from: Instant,
        to: Instant,
    ): List<ScheduleOverride> {
        SchedulePeriods.window(from, to)
        return overrides.overlapping(scheduleId, from, to).sortedBy { it.startsAt }
    }
}
