package mayday.oncall.domain.services

import mayday.organization.domain.model.Team
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.model.Principal
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.secondary.TeamMembershipListener
import mayday.organization.domain.services.Access
import mayday.organization.domain.services.CanRead
import mayday.organization.domain.services.CanWrite
import mayday.organization.domain.services.caller
import mayday.oncall.domain.model.OnCall
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.Shift
import mayday.oncall.domain.model.ShiftUnit
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.secondary.ScheduleRepository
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

private val MAX_WINDOW: Duration = Duration.ofDays(93)
private val MAX_OVERRIDE: Duration = Duration.ofDays(366)

@Service
class OnCallService(
    private val schedules: ScheduleRepository,
    private val overrides: OverrideRepository,
    private val identity: Identity,
    private val directory: Organization,
    private val events: EventPublisher,
    private val clock: Clock,
) : OnCallSchedules, TeamMembershipListener {
    override suspend fun create(input: ScheduleInput): Schedule {
        val by = caller()
        val teams = input.teamIds.ifEmpty { throw Invalid("A team is required") }.map { directory.team(it) }.distinctBy { it.id }
        requireOwner(by, teams)
        val now = clock.instant()
        val s = validated(Schedule(Ids.new(), teams.map { it.id }, input.name.trim(), input.timeZone, input.rotationStart, input.shiftLength, input.shiftUnit,
            input.participants, input.description, now, now))
        schedules.save(s, null)
        changed(s.teamIds, s.id)
        return s
    }

    override suspend fun update(id: String, input: ScheduleInput, expectedVersion: Long?): Schedule {
        val by = caller()
        val cur = schedules.get(id) ?: throw NotFound("Schedule")
        requireOwner(by, cur.teamIds.map { directory.team(it) })
        val teamIds = input.teamIds.map { directory.team(it).id }.distinct().ifEmpty { cur.teamIds }
        if (teamIds != cur.teamIds) requireOwner(by, teamIds.map { directory.team(it) })
        if (expectedVersion != null && expectedVersion != cur.version) throw Conflict("The schedule changed. Reload and try again.")
        val s = validated(cur.copy(teamIds = teamIds, name = input.name.trim(), timeZone = input.timeZone, rotationStart = input.rotationStart, shiftLength = input.shiftLength,
            shiftUnit = input.shiftUnit, participants = input.participants, description = input.description, updatedAt = clock.instant(), version = cur.version + 1))
        schedules.save(s, cur.version)
        changed(s.teamIds, s.id)
        return s
    }

    override suspend fun delete(id: String) {
        val by = caller()
        val s = schedules.get(id) ?: throw NotFound("Schedule")
        requireOwner(by, s.teamIds.map { directory.team(it) })
        overrides.deleteBySchedule(s.id)
        schedules.delete(s.id)
        changed(s.teamIds, s.id)
    }

    @CanWrite
    override suspend fun createOverride(input: OverrideInput): ScheduleOverride {
        val by = caller()
        val s = schedules.get(input.scheduleId) ?: throw NotFound("Schedule")
        val teams = s.teamIds.map { directory.team(it) }
        val owner = isLead(by, teams)
        if (!owner && (by.user?.id != input.userId || teams.none { by.user.teams[it.id] != null })) {
            throw Forbidden("Team members can add only themselves as an override. Team leads can add any team member.")
        }
        val target = identity.user(input.userId)
        if (teams.none { target.teams[it.id] != null }) throw Invalid("${target.name} is not a member of a team of the schedule")
        if (target.disabled) throw Invalid("${target.name} is disabled")
        if (!input.startsAt.isBefore(input.endsAt)) throw Invalid("The override must end after it starts")
        if (!input.endsAt.isAfter(clock.instant())) throw Invalid("The override must end in the future")
        if (Duration.between(input.startsAt, input.endsAt) > MAX_OVERRIDE) throw Invalid("An override can be at most 366 days long")
        val o = ScheduleOverride(Ids.new(), s.id, s.teamIds, target.id, input.startsAt, input.endsAt, input.reason.trim().take(500),
            by.user?.id ?: by.actor.id, clock.instant())
        overrides.save(o)
        changed(s.teamIds, s.id)
        return o
    }

    @CanWrite
    override suspend fun deleteOverride(id: String) {
        val by = caller()
        val o = overrides.get(id) ?: throw NotFound("Override")
        if (!isLead(by, o.teamIds.map { directory.team(it) }) && by.user?.id != o.userId) {
            throw Forbidden("Only a team lead and the person who covers can remove an override")
        }
        overrides.delete(o.id)
        changed(o.teamIds, o.scheduleId)
    }

    @CanRead
    override suspend fun shifts(scheduleId: String, from: Instant, to: Instant): List<Shift> {
        Rotation.window(from, to)
        val s = schedules.get(scheduleId) ?: throw NotFound("Schedule")
        return compute(s, from, to)
    }

    @CanRead
    override suspend fun onCall(teamIds: List<String>, at: Instant?): List<OnCall> {
        val t = at ?: clock.instant()
        val list = if (teamIds.isEmpty()) schedules.list() else teamIds.flatMap { schedules.byTeam(directory.team(it).id) }.distinctBy { it.id }
        return list.sortedWith(compareBy({ it.teamIds.first() }, { it.name.lowercase() })).map { s ->
            val first = compute(s, t, t.plus(horizon(s))).firstOrNull()
            OnCall(s.id, s.name, s.teamIds, first?.userId, first?.endsAt, first?.overrideId)
        }
    }

    override suspend fun onCallFor(scheduleId: String, at: Instant): String? {
        val s = schedules.get(scheduleId) ?: return null
        return compute(s, at, at.plusSeconds(1)).firstOrNull()?.userId
    }

    override suspend fun exists(scheduleId: String): Boolean = schedules.get(scheduleId) != null

    /** A person who leaves a team leaves the rotations that no other team of theirs services, and their future overrides there end. */
    override suspend fun membershipRemoved(teamId: String, userId: String) {
        val now = clock.instant()
        val stays = identity.byIds(listOf(userId)).firstOrNull()?.teams?.keys.orEmpty() - teamId
        for (s in schedules.byTeam(teamId)) {
            if (userId !in s.participants || s.teamIds.any { it in stays }) continue
            val updated = s.copy(participants = s.participants - userId, updatedAt = now, version = s.version + 1)
            runCatching { schedules.save(updated, s.version) }
        }
        for (o in overrides.endingAfter(teamId, userId, now)) {
            if (o.teamIds.any { it in stays }) continue
            if (o.startsAt >= now) overrides.delete(o.id) else overrides.save(o.copy(endsAt = now))
        }
        changed(listOf(teamId), "")
    }

    private suspend fun compute(s: Schedule, from: Instant, to: Instant): List<Shift> =
        Rotation.apply(Rotation.shifts(s, from, to), overrides.overlapping(s.id, from, to))

    private fun horizon(s: Schedule): Duration = when (s.shiftUnit) {
        ShiftUnit.HOURS -> Duration.ofHours(s.shiftLength.toLong())
        ShiftUnit.DAYS -> Duration.ofDays(s.shiftLength.toLong())
        ShiftUnit.WEEKS -> Duration.ofDays(7L * s.shiftLength)
    }.multipliedBy(2).coerceAtMost(MAX_WINDOW)

    private fun isLead(by: Principal, teams: List<Team>) = teams.any { Access.isTeamAdmin(by, it.id, it.projectId) }

    /** A lead of every team of the schedule. */
    private fun requireOwner(by: Principal, teams: List<Team>) {
        Access.requireWrite(by)
        if (!teams.all { Access.isTeamAdmin(by, it.id, it.projectId) }) throw Forbidden("Only the team leads of the schedule teams change the schedule")
    }

    private suspend fun validated(s: Schedule): Schedule {
        if (s.name.isBlank()) throw Invalid("Name is required")
        Rotation.zone(s.timeZone)
        val max = when (s.shiftUnit) { ShiftUnit.HOURS -> 24 * 31; ShiftUnit.DAYS -> 365; ShiftUnit.WEEKS -> 52 }
        if (s.shiftLength !in 1..max) throw Invalid("Shift length must be from 1 to $max ${s.shiftUnit.name.lowercase()}")
        if (s.participants.size != s.participants.toSet().size) throw Invalid("A person can be in a rotation only once")
        for (id in s.participants) {
            val u = identity.byIds(listOf(id)).firstOrNull() ?: throw Invalid("Unknown user $id")
            if (s.teamIds.none { u.teams[it] != null }) throw Invalid("${u.name} is not a member of a team of the schedule")
        }
        return s
    }

    private suspend fun changed(teamIds: List<String>, scheduleId: String) =
        events.publish(DomainEvent("oncall.changed", scheduleId, clock.instant(), teamIds))
}
