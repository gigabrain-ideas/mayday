package mayday.oncall.domain.services

import mayday.oncall.domain.model.OnCall
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.ScheduleOverrideView
import mayday.oncall.domain.model.SchedulePeriod
import mayday.oncall.domain.model.SchedulePermissions
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.Team
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.secondary.TeamMembershipListener
import mayday.organization.domain.services.Access
import mayday.organization.domain.services.CanRead
import mayday.organization.domain.services.CanWrite
import mayday.organization.domain.services.caller
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.secondary.EventPublisher
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val MAX_OVERRIDE: Duration = Duration.ofDays(366)
private const val MAX_ROTATIONS = 10
private const val MAX_WINDOWS = 12

@Service
class OnCallService(
    private val schedules: ScheduleRepository,
    private val overrides: OverrideRepository,
    private val identity: Identity,
    private val directory: Organization,
    private val events: EventPublisher,
    private val clock: Clock,
) : OnCallSchedules,
    TeamMembershipListener {
    override suspend fun create(input: ScheduleInput): Schedule {
        val by = caller()
        val teams =
            input.teamIds
                .ifEmpty { throw Invalid("A team is required") }
                .map { directory.team(it) }
                .distinctBy { it.id }
        requireOwner(by, teams)
        val now = clock.instant()
        val s =
            validated(
                Schedule(
                    Ids.new(),
                    teams.map {
                        it.id
                    },
                    input.name.trim(),
                    input.timeZone,
                    input.rotations.map { it.trimmed() },
                    input.description.orEmpty(),
                    now,
                    now,
                ),
            )
        schedules.save(s, null)
        changed(s.teamIds, s.id)
        return s
    }

    override suspend fun update(
        id: UUID,
        input: ScheduleInput,
        expectedVersion: Long?,
    ): Schedule {
        val by = caller()
        val cur = schedules.get(id) ?: throw NotFound("Schedule")
        requireOwner(by, cur.teamIds.map { directory.team(it) })
        val teamIds =
            input.teamIds
                .map { directory.team(it).id }
                .distinct()
                .ifEmpty { cur.teamIds }
        if (teamIds != cur.teamIds) requireOwner(by, teamIds.map { directory.team(it) })
        if (expectedVersion != null && expectedVersion != cur.version) throw Conflict("The schedule changed. Reload and try again.")
        val s =
            validated(
                cur.copy(
                    teamIds = teamIds,
                    name = input.name.trim(),
                    timeZone = input.timeZone,
                    rotations = input.rotations.map { it.trimmed() }.ifEmpty { cur.rotations },
                    description = input.description ?: cur.description,
                    updatedAt = clock.instant(),
                    version =
                        cur.version + 1,
                ),
            )
        schedules.save(s, cur.version)
        changed(s.teamIds, s.id)
        return s
    }

    override suspend fun delete(id: UUID) {
        val by = caller()
        val s = schedules.get(id) ?: throw NotFound("Schedule")
        requireOwner(by, s.teamIds.map { directory.team(it) })
        schedules.delete(s.id)
        changed(s.teamIds, s.id)
    }

    @CanWrite
    override suspend fun createOverride(input: OverrideInput): ScheduleOverrideView {
        val by = caller()
        val s = schedules.get(input.scheduleId) ?: throw NotFound("Schedule")
        val teams = s.teamIds.map { directory.team(it) }
        if (!isLead(by, teams) && (by.user?.id != input.userId || !coversSelf(by, teams))) {
            throw Forbidden("Team members can add only themselves as an override. Team leads can add any team member.")
        }
        val target = identity.user(input.userId)
        if (teams.none { target.teams[it.id] != null }) throw Invalid("${target.name} is not a member of a team of the schedule")
        if (target.disabled) throw Invalid("${target.name} is disabled")
        if (!input.startsAt.isBefore(input.endsAt)) throw Invalid("The override must end after it starts")
        if (!input.endsAt.isAfter(clock.instant())) throw Invalid("The override must end in the future")
        if (Duration.between(input.startsAt, input.endsAt) > MAX_OVERRIDE) throw Invalid("An override can be at most 366 days long")
        val o =
            ScheduleOverride(
                Ids.new(),
                s.id,
                target.id,
                input.startsAt,
                input.endsAt,
                input.reason.trim().take(500),
                by.user?.id ?: by.actor.id ?: throw Forbidden("Only a person or an agent covers a schedule"),
                clock.instant(),
            )
        overrides.save(o)
        changed(s.teamIds, s.id)
        return ScheduleOverrideView(o, s.teamIds)
    }

    @CanWrite
    override suspend fun deleteOverride(id: UUID) {
        val by = caller()
        val o = overrides.get(id) ?: throw NotFound("Override")
        val s = schedules.get(o.scheduleId) ?: throw NotFound("Schedule")
        if (!canRemove(by, o, s.teamIds.map { directory.team(it) })) {
            throw Forbidden("Only a team lead and the person who covers can remove an override")
        }
        overrides.delete(o.id)
        changed(s.teamIds, s.id)
    }

    @CanRead
    override suspend fun permissions(schedules: List<Schedule>): Map<UUID, SchedulePermissions> {
        val by = caller()
        val write = Access.canWrite(by)
        val teams = directory.teams().associateBy { it.id }
        return schedules.associate { s ->
            val own = s.teamIds.mapNotNull(teams::get)
            s.id to SchedulePermissions(isOwner(by, own), write && coversSelf(by, own), write && isLead(by, own))
        }
    }

    @CanRead
    override suspend fun removable(overrides: List<ScheduleOverrideView>): Set<UUID> {
        val by = caller()
        if (overrides.isEmpty() || !Access.canWrite(by)) return emptySet()
        val teams = directory.teams().associateBy { it.id }
        return overrides.filter { canRemove(by, it.override, it.teamIds.mapNotNull(teams::get)) }.mapTo(mutableSetOf()) { it.override.id }
    }

    @CanRead
    override suspend fun periods(
        scheduleId: UUID,
        from: Instant,
        to: Instant,
    ): List<SchedulePeriod> {
        SchedulePeriods.window(from, to)
        val s = schedules.get(scheduleId) ?: throw NotFound("Schedule")
        return compute(s, from, to)
    }

    @CanRead
    override suspend fun onCall(
        teamIds: List<UUID>,
        at: Instant?,
    ): List<OnCall> {
        val t = at ?: clock.instant()
        val list =
            if (teamIds.isEmpty()) {
                schedules.list()
            } else {
                teamIds
                    .flatMap {
                        schedules.byTeam(
                            directory.team(it).id,
                        )
                    }.distinctBy { it.id }
            }
        return list.sortedWith(compareBy({ it.teamIds.first() }, { it.name.lowercase() })).map { s ->
            val first = compute(s, t, t.plus(horizon(s))).firstOrNull()
            OnCall(s.id, s.name, s.teamIds, first?.userId, first?.endsAt, first?.overrideId)
        }
    }

    override suspend fun onCallFor(
        scheduleId: UUID,
        at: Instant,
    ): UUID? {
        val s = schedules.get(scheduleId) ?: return null
        return compute(s, at, at.plusSeconds(1)).firstOrNull()?.userId
    }

    override suspend fun exists(scheduleId: UUID): Boolean = schedules.get(scheduleId) != null

    /** A person who leaves a team leaves the rotations that no other team of theirs services, and their future overrides there end. */
    override suspend fun membershipRemoved(
        teamId: UUID,
        userId: UUID,
    ) {
        val now = clock.instant()
        val stays =
            retryLostRace("Read the other teams of user $userId") {
                identity
                    .byIds(listOf(userId))
                    .firstOrNull()
                    ?.teams
                    ?.keys
                    .orEmpty() - teamId
            } ?: return

        fun leavesWith(s: Schedule) = s.teamIds.none { it in stays }
        val left = mutableSetOf<UUID>()
        for (listed in retryLostRace("Read the schedules of team $teamId") { schedules.byTeam(teamId) }.orEmpty()) {
            var leaves = leavesWith(listed)
            retryLostRace("Save schedule ${listed.id} without user $userId") {
                val s = schedules.get(listed.id)
                leaves = s != null && leavesWith(s)
                if (s == null || !leaves || userId !in s.participants) return@retryLostRace
                val rotations = s.rotations.map { it.copy(participants = it.participants - userId) }
                schedules.save(s.copy(rotations = rotations, updatedAt = now, version = s.version + 1), s.version)
            }
            if (leaves) left += listed.id
        }
        val ending = retryLostRace("Read the overrides of user $userId") { overrides.endingAfter(teamId, userId, now) }.orEmpty()
        for (o in ending) {
            if (o.scheduleId !in left) continue
            retryLostRace("End override ${o.id} of user $userId") {
                if (o.startsAt >= now) overrides.delete(o.id) else overrides.save(o.copy(endsAt = now))
            }
        }
        changed(listOf(teamId), null)
    }

    private suspend fun compute(
        s: Schedule,
        from: Instant,
        to: Instant,
    ): List<SchedulePeriod> = SchedulePeriods.resolve(s, overrides.overlapping(s.id, from, to), from, to)

    private fun horizon(s: Schedule): Duration =
        (
            s.rotations.maxOfOrNull {
                SchedulePeriods.length(it)
            } ?: Duration.ZERO
        ).multipliedBy(2).coerceAtLeast(Duration.ofDays(2)).coerceAtMost(SchedulePeriods.MAX_WINDOW)

    private fun ScheduleRotation.trimmed() = copy(name = name.trim())

    private fun isLead(
        by: Principal,
        teams: List<Team>,
    ) = teams.any { Access.isTeamAdmin(by, it.id, it.projectId) }

    private fun coversSelf(
        by: Principal,
        teams: List<Team>,
    ) = teams.any { by.user?.teams?.get(it.id) != null }

    private fun canRemove(
        by: Principal,
        override: ScheduleOverride,
        teams: List<Team>,
    ) = isLead(by, teams) || by.user?.id == override.userId

    /** A lead of every team of the schedule. */
    private fun isOwner(
        by: Principal,
        teams: List<Team>,
    ) = teams.all { Access.managesOnCall(by, it) }

    private fun requireOwner(
        by: Principal,
        teams: List<Team>,
    ) {
        Access.requireWrite(by)
        if (!isOwner(by, teams)) throw Forbidden("Only the team leads of the schedule teams change the schedule")
    }

    private suspend fun validated(s: Schedule): Schedule {
        if (s.name.isBlank()) throw Invalid("Name is required")
        SchedulePeriods.zone(s.timeZone)
        if (s.rotations.size > MAX_ROTATIONS) throw Invalid("A schedule has at most $MAX_ROTATIONS rotations")
        for (r in s.rotations) {
            val max =
                when (r.periodUnit) {
                    PeriodUnit.HOURS -> 24 * 31
                    PeriodUnit.DAYS -> 365
                    PeriodUnit.WEEKS -> 52
                }
            if (r.periodLength !in 1..max) throw Invalid("A period must be from 1 to $max ${r.periodUnit.name.lowercase()}")
            if (r.participants.size != r.participants.toSet().size) throw Invalid("A person can be in a rotation only once")
            if (r.windows.size > MAX_WINDOWS) throw Invalid("A rotation has at most $MAX_WINDOWS windows a day")
            if (r.windows.any { it.start == it.end }) throw Invalid("A window must end at another time than it starts")
        }
        val users = identity.byIds(s.participants.toList()).associateBy { it.id }
        for (id in s.participants) {
            val u = users[id] ?: throw Invalid("Unknown user $id")
            if (s.teamIds.none { u.teams[it] != null }) throw Invalid("${u.name} is not a member of a team of the schedule")
        }
        return s
    }

    private suspend fun changed(
        teamIds: List<UUID>,
        scheduleId: UUID?,
    ) = events.publish(DomainEvent("oncall.changed", scheduleId, clock.instant(), teamIds))
}
