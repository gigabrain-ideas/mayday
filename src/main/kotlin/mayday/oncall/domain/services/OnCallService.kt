package mayday.oncall.domain.services

import org.springframework.stereotype.Service
import mayday.directory.domain.primary.Directory
import mayday.directory.domain.model.Team
import mayday.identity.domain.services.Access
import mayday.identity.domain.model.Principal
import mayday.identity.domain.secondary.TeamMembershipListener
import mayday.identity.domain.primary.Identity
import mayday.oncall.domain.primary.OnCallSchedules
import java.time.Clock
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.secondary.EventPublisher
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import java.time.Duration
import java.time.Instant
import mayday.oncall.domain.model.OnCall
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.oncall.domain.model.Shift
import mayday.oncall.domain.model.ShiftUnit

private val MAX_WINDOW: Duration = Duration.ofDays(93)
private val MAX_OVERRIDE: Duration = Duration.ofDays(366)

@Service
class OnCallService(
    private val schedules: ScheduleRepository,
    private val overrides: OverrideRepository,
    private val identity: Identity,
    private val directory: Directory,
    private val events: EventPublisher,
    private val clock: Clock,
) : OnCallSchedules, TeamMembershipListener {
    override suspend fun schedules(by: Principal, teamId: String?): List<Schedule> {
        Access.requireRead(by)
        val list = if (teamId.isNullOrBlank()) schedules.list() else schedules.byTeam(directory.team(teamId).id)
        return list.sortedWith(compareBy({ it.teamId }, { it.name.lowercase() }))
    }

    override suspend fun schedule(by: Principal, id: String): Schedule {
        Access.requireRead(by)
        return schedules.get(id) ?: throw NotFound("Schedule")
    }

    override suspend fun create(by: Principal, input: ScheduleInput): Schedule {
        val team = directory.team(input.teamId)
        requireOwner(by, team)
        val now = clock.instant()
        val s = validated(Schedule(Ids.new(), team.id, input.name.trim(), input.timeZone, input.rotationStart, input.shiftLength, input.shiftUnit,
            input.participants, input.description, now, now))
        schedules.save(s, null)
        changed(s.teamId, s.id)
        return s
    }

    override suspend fun update(by: Principal, id: String, input: ScheduleInput, expectedVersion: Long?): Schedule {
        val cur = schedules.get(id) ?: throw NotFound("Schedule")
        requireOwner(by, directory.team(cur.teamId))
        if (expectedVersion != null && expectedVersion != cur.version) throw Conflict("The schedule changed. Reload and try again.")
        val s = validated(cur.copy(name = input.name.trim(), timeZone = input.timeZone, rotationStart = input.rotationStart, shiftLength = input.shiftLength,
            shiftUnit = input.shiftUnit, participants = input.participants, description = input.description, updatedAt = clock.instant(), version = cur.version + 1))
        schedules.save(s, cur.version)
        changed(s.teamId, s.id)
        return s
    }

    override suspend fun delete(by: Principal, id: String) {
        val s = schedules.get(id) ?: throw NotFound("Schedule")
        requireOwner(by, directory.team(s.teamId))
        overrides.deleteBySchedule(s.id)
        schedules.delete(s.id)
        changed(s.teamId, s.id)
    }

    override suspend fun createOverride(by: Principal, input: OverrideInput): ScheduleOverride {
        Access.requireWrite(by)
        val s = schedules.get(input.scheduleId) ?: throw NotFound("Schedule")
        val team = directory.team(s.teamId)
        val owner = Access.isTeamAdmin(by, team.id, team.projectId)
        if (!owner && (by.user?.id != input.userId || by.user.teams[team.id] == null)) {
            throw Forbidden("Team members can add only themselves as an override. Team owners can add any team member.")
        }
        val target = identity.user(input.userId)
        if (target.teams[team.id] == null) throw Invalid("${target.name} is not a member of ${team.name}")
        if (target.disabled) throw Invalid("${target.name} is disabled")
        if (!input.startsAt.isBefore(input.endsAt)) throw Invalid("The override must end after it starts")
        if (!input.endsAt.isAfter(clock.instant())) throw Invalid("The override must end in the future")
        if (Duration.between(input.startsAt, input.endsAt) > MAX_OVERRIDE) throw Invalid("An override can be at most 366 days long")
        val o = ScheduleOverride(Ids.new(), s.id, team.id, target.id, input.startsAt, input.endsAt, input.reason.trim().take(500),
            by.user?.id ?: by.actor.id, clock.instant())
        overrides.save(o)
        changed(team.id, s.id)
        return o
    }

    override suspend fun deleteOverride(by: Principal, id: String) {
        Access.requireWrite(by)
        val o = overrides.get(id) ?: throw NotFound("Override")
        val team = directory.team(o.teamId)
        if (!Access.isTeamAdmin(by, team.id, team.projectId) && by.user?.id != o.userId) {
            throw Forbidden("Only team owners and the person who covers can remove an override")
        }
        overrides.delete(o.id)
        changed(team.id, o.scheduleId)
    }

    override suspend fun overrides(by: Principal, scheduleId: String, from: Instant, to: Instant): List<ScheduleOverride> {
        Access.requireRead(by)
        window(from, to)
        return overrides.overlapping(scheduleId, from, to).sortedBy { it.startsAt }
    }

    override suspend fun shifts(by: Principal, scheduleId: String, from: Instant, to: Instant): List<Shift> {
        Access.requireRead(by)
        window(from, to)
        val s = schedules.get(scheduleId) ?: throw NotFound("Schedule")
        return compute(s, from, to)
    }

    override suspend fun onCall(by: Principal, teamIds: List<String>, at: Instant?): List<OnCall> {
        Access.requireRead(by)
        val t = at ?: clock.instant()
        val list = if (teamIds.isEmpty()) schedules.list() else teamIds.flatMap { schedules.byTeam(directory.team(it).id) }
        return list.sortedWith(compareBy({ it.teamId }, { it.name.lowercase() })).map { s ->
            val first = compute(s, t, t.plus(horizon(s))).firstOrNull()
            OnCall(s.id, s.name, s.teamId, first?.userId, first?.endsAt, first?.overrideId)
        }
    }

    override suspend fun onCallFor(scheduleId: String, at: Instant): String? {
        val s = schedules.get(scheduleId) ?: return null
        return compute(s, at, at.plusSeconds(1)).firstOrNull()?.userId
    }

    override suspend fun exists(scheduleId: String): Boolean = schedules.get(scheduleId) != null

    /** A person who leaves a team leaves its rotations, and their future overrides of that team end. */
    override suspend fun membershipRemoved(teamId: String, userId: String) {
        val now = clock.instant()
        for (s in schedules.byTeam(teamId)) {
            if (userId !in s.participants) continue
            val updated = s.copy(participants = s.participants - userId, updatedAt = now, version = s.version + 1)
            runCatching { schedules.save(updated, s.version) }
        }
        for (o in overrides.endingAfter(teamId, userId, now)) {
            if (o.startsAt >= now) overrides.delete(o.id) else overrides.save(o.copy(endsAt = now))
        }
        changed(teamId, "")
    }

    private suspend fun compute(s: Schedule, from: Instant, to: Instant): List<Shift> =
        Rotation.apply(Rotation.shifts(s, from, to), overrides.overlapping(s.id, from, to))

    private fun horizon(s: Schedule): Duration = when (s.shiftUnit) {
        ShiftUnit.HOURS -> Duration.ofHours(s.shiftLength.toLong())
        ShiftUnit.DAYS -> Duration.ofDays(s.shiftLength.toLong())
        ShiftUnit.WEEKS -> Duration.ofDays(7L * s.shiftLength)
    }.multipliedBy(2).coerceAtMost(MAX_WINDOW)

    private fun window(from: Instant, to: Instant) {
        if (!from.isBefore(to)) throw Invalid("'to' must be after 'from'")
        if (Duration.between(from, to) > MAX_WINDOW) throw Invalid("The time window can be at most 93 days")
    }

    private fun requireOwner(by: Principal, team: Team) {
        Access.requireWrite(by)
        if (!Access.isTeamAdmin(by, team.id, team.projectId)) throw Forbidden("Only team owners change schedules")
    }

    private suspend fun validated(s: Schedule): Schedule {
        if (s.name.isBlank()) throw Invalid("Name is required")
        Rotation.zone(s.timeZone)
        val max = when (s.shiftUnit) { ShiftUnit.HOURS -> 24 * 31; ShiftUnit.DAYS -> 365; ShiftUnit.WEEKS -> 52 }
        if (s.shiftLength !in 1..max) throw Invalid("Shift length must be from 1 to $max ${s.shiftUnit.name.lowercase()}")
        if (s.participants.size != s.participants.toSet().size) throw Invalid("A person can be in a rotation only once")
        for (id in s.participants) {
            val u = identity.byIds(listOf(id)).firstOrNull() ?: throw Invalid("Unknown user $id")
            if (u.teams[s.teamId] == null) throw Invalid("${u.name} is not a member of the team")
        }
        return s
    }

    private suspend fun changed(teamId: String, scheduleId: String) =
        events.publish(DomainEvent("oncall.changed", scheduleId, clock.instant(), listOf(teamId)))
}
