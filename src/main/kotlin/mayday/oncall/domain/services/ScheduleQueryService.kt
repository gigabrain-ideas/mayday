package mayday.oncall.domain.services

import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverrideView
import mayday.oncall.domain.primary.ScheduleQueries
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.services.CanRead
import mayday.shared.domain.model.NotFound
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.UUID

@Service
class ScheduleQueryService(
    private val schedules: ScheduleRepository,
    private val overrides: OverrideRepository,
    private val directory: Organization,
) : ScheduleQueries {
    @CanRead
    override suspend fun schedules(teamId: UUID?): List<Schedule> {
        val list = if (teamId == null) schedules.list() else schedules.byTeam(directory.team(teamId).id)
        return list.sortedWith(compareBy({ it.teamIds.first() }, { it.name.lowercase() }))
    }

    @CanRead
    override suspend fun schedule(id: UUID): Schedule = schedules.get(id) ?: throw NotFound("Schedule")

    @CanRead
    override suspend fun overrides(
        scheduleId: UUID,
        from: Instant,
        to: Instant,
    ): List<ScheduleOverrideView> {
        SchedulePeriods.window(from, to)
        val teamIds = schedules.get(scheduleId)?.teamIds ?: return emptyList()
        return overrides.overlapping(scheduleId, from, to).sortedBy { it.startsAt }.map { ScheduleOverrideView(it, teamIds) }
    }
}
