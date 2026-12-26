package mayday.oncall.domain.primary

import kotlinx.coroutines.CancellationException
import mayday.AppSettings
import mayday.ComponentTest
import mayday.Fixture
import mayday.audit.domain.primary.AuditTrail
import mayday.eventually
import mayday.oncall.domain.model.DailyWindow
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPolicyInput
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.SchedulePermissions
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.model.TargetKind
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.primary.ScheduleQueries
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.oncall.domain.services.OnCallService
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.secondary.AgentIdentityLookup
import mayday.organization.domain.secondary.DelegationTokens
import mayday.organization.domain.services.GroupSync
import mayday.organization.domain.services.IdentityService
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Unavailable
import mayday.suspendTest
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ComponentTest
class OnCallTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val oncall: OnCallSchedules,
        private val onCallQ: ScheduleQueries,
        private val identity: Identity,
        private val escalations: Escalations,
        private val beans: BeanFactory,
    ) {
        private val now = Instant.now().truncatedTo(ChronoUnit.HOURS)

        private fun rotation(
            vararg people: UUID,
            start: Instant = now.minus(Duration.ofDays(1)),
            length: Int = 1,
            windows: List<DailyWindow> = emptyList(),
        ) = listOf(ScheduleRotation(startsAt = start, periodLength = length, participants = people.toList(), windows = windows))

        private suspend fun schedule() =
            asCaller(f.lead) {
                oncall.create(ScheduleInput(listOf(f.team.id), "Primary", "UTC", rotation(f.teamAdminUser.id, f.memberUser.id)))
            }

        @Test
        fun `only team owners create and change schedules`() =
            suspendTest {
                assertFailsWith<Forbidden> {
                    asCaller(f.member) { oncall.create(ScheduleInput(listOf(f.team.id), "Mine", rotations = rotation(start = now))) }
                }
                assertFailsWith<Forbidden> {
                    asCaller(f.lead) { oncall.create(ScheduleInput(listOf(f.other.id), "Not mine", rotations = rotation(start = now))) }
                }
                val s = schedule()
                assertEquals(f.teamAdminUser.id, asCaller(f.viewer) { oncall.onCall(listOf(f.team.id), null) }.single().userId)
                assertFailsWith<Forbidden> { asCaller(f.member) { oncall.delete(s.id) } }
                asCaller(f.admin) { oncall.update(s.id, ScheduleInput(name = "Primary 2", rotations = s.rotations), s.version) }
                assertFailsWith<Conflict> {
                    asCaller(f.lead) { oncall.update(s.id, ScheduleInput(name = "stale", rotations = rotation(start = now)), s.version) }
                }
            }

        @Test
        fun `a team lead renames a schedule and its rotations and description stay until the lead clears the description`() =
            suspendTest {
                val s =
                    asCaller(f.lead) {
                        oncall.create(
                            ScheduleInput(listOf(f.team.id), "Nights", "UTC", rotation(f.memberUser.id), "Call the database vendor first"),
                        )
                    }
                val renamed = asCaller(f.lead) { oncall.update(s.id, ScheduleInput(name = "Weekends"), s.version) }
                assertEquals("Weekends", renamed.name)
                assertEquals("Call the database vendor first", renamed.description)
                assertEquals(s.rotations, renamed.rotations)
                val cleared = asCaller(f.lead) { oncall.update(s.id, ScheduleInput(name = "Weekends", description = ""), renamed.version) }
                assertEquals("", cleared.description)
            }

        @Test
        fun `a schedule of two teams needs a lead of each team and serves both`() =
            suspendTest {
                val input = ScheduleInput(listOf(f.team.id, f.other.id), "Shared", "UTC", rotation(f.teamAdminUser.id))
                assertFailsWith<Forbidden> { asCaller(f.lead) { oncall.create(input) } }
                val s = asCaller(f.admin) { oncall.create(input) }
                assertEquals(listOf(f.team.id, f.other.id), s.teamIds)
                assertEquals(
                    f.teamAdminUser.id,
                    asCaller(f.viewer) { oncall.onCall(listOf(f.other.id), null) }.single { it.scheduleId == s.id }.userId,
                )
                assertFailsWith<Forbidden> {
                    asCaller(
                        f.lead,
                    ) { oncall.update(s.id, ScheduleInput(name = "Mine", rotations = s.rotations), s.version) }
                }
            }

        @Test
        fun `schedules reject people outside the team, bad zones and bad lengths`() =
            suspendTest {
                assertFailsWith<Invalid> {
                    asCaller(f.lead) { oncall.create(ScheduleInput(listOf(f.team.id), "X", rotations = rotation(f.viewerUser.id))) }
                }
                assertFailsWith<Invalid> {
                    asCaller(f.lead) { oncall.create(ScheduleInput(listOf(f.team.id), "X", "Mars/Olympus", rotation(start = now))) }
                }
                assertFailsWith<Invalid> {
                    asCaller(f.lead) { oncall.create(ScheduleInput(listOf(f.team.id), "X", rotations = rotation(start = now, length = 0))) }
                }
                assertFailsWith<Invalid> {
                    asCaller(
                        f.lead,
                    ) { oncall.create(ScheduleInput(listOf(f.team.id), "X", rotations = rotation(f.memberUser.id, f.memberUser.id))) }
                }
                assertFailsWith<Invalid> {
                    asCaller(f.lead) {
                        oncall.create(
                            ScheduleInput(
                                listOf(f.team.id),
                                "X",
                                rotations = rotation(windows = listOf(DailyWindow(LocalTime.NOON, LocalTime.NOON))),
                            ),
                        )
                    }
                }
                assertFailsWith<Invalid> {
                    asCaller(f.lead) { oncall.create(ScheduleInput(listOf(f.team.id), "X", rotations = (1..11).flatMap { rotation() })) }
                }
            }

        @Test
        fun `a member covers for the owner with an override for a set period`() =
            suspendTest {
                val s = schedule()
                val o =
                    asCaller(
                        f.member,
                    ) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofDays(2)), "Lead is sick")) }
                val current = asCaller(f.viewer) { oncall.onCall(listOf(f.team.id), now.plus(Duration.ofHours(1))) }.single()
                assertEquals(f.memberUser.id, current.userId)
                assertEquals(o.override.id, current.overrideId)
                assertEquals(now.plus(Duration.ofDays(2)), current.until)
                assertEquals(
                    f.teamAdminUser.id,
                    asCaller(f.viewer) { oncall.onCall(listOf(f.team.id), now.plus(Duration.ofDays(3))) }.single().userId,
                )
            }

        @Test
        fun `members add only themselves, owners add any team member`() =
            suspendTest {
                val s = schedule()
                assertFailsWith<Forbidden> {
                    asCaller(
                        f.member,
                    ) { oncall.createOverride(OverrideInput(s.id, f.teamAdminUser.id, now, now.plus(Duration.ofHours(4)))) }
                }
                assertFailsWith<Forbidden> {
                    asCaller(f.viewer) { oncall.createOverride(OverrideInput(s.id, f.viewerUser.id, now, now.plus(Duration.ofHours(4)))) }
                }
                val o = asCaller(f.lead) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofHours(4)))) }
                assertTrue(asCaller(f.viewer) { onCallQ.overrides(s.id, now, now.plus(Duration.ofDays(1))) }.any { it == o })
                assertFailsWith<Invalid> {
                    asCaller(f.admin) { oncall.createOverride(OverrideInput(s.id, f.viewerUser.id, now, now.plus(Duration.ofHours(4)))) }
                }
            }

        private suspend fun may(
            by: Principal,
            s: Schedule,
        ) = asCaller(by) { oncall.permissions(listOf(s)) }.getValue(s.id)

        @Test
        fun `a lead of one team covers a shared schedule but only a lead of every team manages it`() =
            suspendTest {
                val shared =
                    asCaller(f.admin) {
                        oncall.create(ScheduleInput(listOf(f.team.id, f.other.id), "Shared", "UTC", rotation(f.teamAdminUser.id)))
                    }
                assertEquals(SchedulePermissions(manage = false, coverSelf = true, coverOthers = true), may(f.lead, shared))
                assertEquals(SchedulePermissions(manage = true, coverSelf = false, coverOthers = true), may(f.admin, shared))
                val leadOfBoth = f.teamAdminUser.copy(teams = mapOf(f.team.id to TeamRole.ADMIN, f.other.id to TeamRole.ADMIN))
                assertEquals(SchedulePermissions(manage = true, coverSelf = true, coverOthers = true), may(f.signedIn(leadOfBoth), shared))
            }

        @Test
        fun `a member covers a schedule only in person, and a viewer or a read-only token changes nothing`() =
            suspendTest {
                val s = schedule()
                val nothing = SchedulePermissions(manage = false, coverSelf = false, coverOthers = false)
                assertEquals(SchedulePermissions(manage = false, coverSelf = true, coverOthers = false), may(f.member, s))
                assertEquals(nothing, may(f.viewer, s))
                val viewerWhoLeads = f.signedIn(f.viewerUser.copy(teams = mapOf(f.team.id to TeamRole.ADMIN)))
                assertEquals(nothing, may(viewerWhoLeads, s))
                assertFailsWith<Forbidden> { asCaller(viewerWhoLeads) { oncall.delete(s.id) } }
                val readOnly = identity.principalForUser(f.teamAdminUser, setOf(TokenScope.READ))
                assertEquals(nothing, may(readOnly, s))
            }

        @Test
        fun `a member can remove their own override and a lead can remove each override`() =
            suspendTest {
                val s = schedule()
                val overrides =
                    asCaller(f.lead) {
                        listOf(f.teamAdminUser.id, f.memberUser.id).map {
                            oncall.createOverride(OverrideInput(s.id, it, now, now.plus(Duration.ofHours(2))))
                        }
                    }
                val (ofLead, ofMember) = overrides.map { it.override.id }
                assertEquals(setOf(ofMember), asCaller(f.member) { oncall.removable(overrides) })
                assertEquals(setOf(ofLead, ofMember), asCaller(f.lead) { oncall.removable(overrides) })
                assertEquals(emptySet(), asCaller(f.viewer) { oncall.removable(overrides) })
            }

        @Test
        fun `overrides must end after they start, end in the future and be at most a year long`() =
            suspendTest {
                val s = schedule()
                assertFailsWith<Invalid> { asCaller(f.lead) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now)) } }
                assertFailsWith<Invalid> {
                    asCaller(f.lead) {
                        oncall.createOverride(
                            OverrideInput(s.id, f.memberUser.id, now.minus(Duration.ofDays(3)), now.minus(Duration.ofDays(2))),
                        )
                    }
                }
                assertFailsWith<Invalid> {
                    asCaller(f.lead) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofDays(400)))) }
                }
            }

        @Test
        fun `only the owner or the person who covers removes an override`() =
            suspendTest {
                val s = schedule()
                val byLead =
                    asCaller(f.lead) { oncall.createOverride(OverrideInput(s.id, f.teamAdminUser.id, now, now.plus(Duration.ofHours(2)))) }
                assertFailsWith<Forbidden> { asCaller(f.member) { oncall.deleteOverride(byLead.override.id) } }
                val mine =
                    asCaller(f.member) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofHours(2)))) }
                asCaller(f.member) { oncall.deleteOverride(mine.override.id) }
                asCaller(f.lead) { oncall.deleteOverride(byLead.override.id) }
                assertTrue(asCaller(f.viewer) { onCallQ.overrides(s.id, now, now.plus(Duration.ofDays(1))) }.isEmpty())
            }

        @Test
        fun `a person who leaves the team leaves the rotation and their future overrides end`() =
            suspendTest {
                val s = schedule()
                asCaller(f.member) {
                    oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now.plus(Duration.ofDays(1)), now.plus(Duration.ofDays(2))))
                }
                asCaller(f.lead) { identity.setTeamMember(f.team.id, f.memberUser.id, null) }
                assertEquals(listOf(f.teamAdminUser.id), asCaller(f.viewer) { onCallQ.schedule(s.id) }.participants.toList())
                assertTrue(asCaller(f.viewer) { onCallQ.overrides(s.id, now, now.plus(Duration.ofDays(30))) }.isEmpty())
            }

        @Test
        fun `a person who leaves the team during their override stays in the past part of it`() =
            suspendTest {
                val s = schedule()
                val start = now.minus(Duration.ofHours(1))
                asCaller(f.lead) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, start, now.plus(Duration.ofDays(1)))) }
                asCaller(f.lead) { identity.setTeamMember(f.team.id, f.memberUser.id, null) }
                val kept = asCaller(f.viewer) { onCallQ.overrides(s.id, start, now.plus(Duration.ofDays(2))) }.single().override
                assertEquals(start, kept.startsAt)
                assertTrue(kept.endsAt < now.plus(Duration.ofHours(2)), "the override ends when the person leaves")
            }

        @Test
        fun `a person who leaves one team of a shared schedule stays on call for the other team`() =
            suspendTest {
                asCaller(f.admin) { identity.setTeamMember(f.other.id, f.memberUser.id, TeamRole.MEMBER) }
                val s =
                    asCaller(f.admin) {
                        oncall.create(
                            ScheduleInput(listOf(f.team.id, f.other.id), "Shared", "UTC", rotation(f.teamAdminUser.id, f.memberUser.id)),
                        )
                    }
                val o =
                    asCaller(f.admin) {
                        oncall.createOverride(
                            OverrideInput(s.id, f.memberUser.id, now.plus(Duration.ofDays(1)), now.plus(Duration.ofDays(2))),
                        )
                    }
                asCaller(f.lead) { identity.setTeamMember(f.team.id, f.memberUser.id, null) }
                assertTrue(f.memberUser.id in asCaller(f.viewer) { onCallQ.schedule(s.id) }.participants)
                assertEquals(
                    listOf(o.override.id),
                    asCaller(f.viewer) { onCallQ.overrides(s.id, now, now.plus(Duration.ofDays(30))) }.map { it.override.id },
                )
            }

        @Test
        fun `a schedule moves to another team and its overrides follow the leads of that team`() =
            suspendTest {
                val s = schedule()
                val o =
                    asCaller(f.admin) {
                        identity.setTeamMember(f.other.id, f.teamAdminUser.id, TeamRole.MEMBER)
                        identity.setTeamMember(f.other.id, f.memberUser.id, TeamRole.ADMIN)
                        val o =
                            oncall.createOverride(
                                OverrideInput(s.id, f.teamAdminUser.id, now.plus(Duration.ofDays(1)), now.plus(Duration.ofDays(2))),
                            )
                        val moved = ScheduleInput(listOf(f.other.id), s.name, s.timeZone, s.rotations)
                        oncall.update(s.id, moved, s.version)
                        identity.setTeamMember(f.team.id, f.viewerUser.id, TeamRole.ADMIN)
                        o
                    }
                val formerLead = f.signedIn(identity.user(f.viewerUser.id))
                assertFailsWith<Forbidden> { asCaller(formerLead) { oncall.deleteOverride(o.override.id) } }
                asCaller(f.signedIn(identity.user(f.memberUser.id))) { oncall.deleteOverride(o.override.id) }
                assertTrue(asCaller(f.viewer) { onCallQ.overrides(s.id, now, now.plus(Duration.ofDays(30))) }.isEmpty())
            }

        @Test
        fun `a lead cannot delete a schedule that an escalation policy pages, and its overrides stay`() =
            suspendTest {
                val s = schedule()
                val levels = listOf(EscalationLevel(5, listOf(EscalationTarget(TargetKind.SCHEDULE, s.id))))
                val policy = asCaller(f.lead) { escalations.create(EscalationPolicyInput(f.team.id, "Default", levels = levels)) }
                val o = asCaller(f.lead) { oncall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofDays(1)))) }

                suspend fun overrides() =
                    asCaller(f.viewer) { onCallQ.overrides(s.id, now, now.plus(Duration.ofDays(1))) }.map { it.override.id }
                assertFailsWith<Conflict> { asCaller(f.lead) { oncall.delete(s.id) } }
                assertEquals(listOf(o.override.id), overrides())
                asCaller(f.lead) {
                    escalations.delete(policy.id)
                    oncall.delete(s.id)
                }
                assertTrue(overrides().isEmpty())
            }

        @Test
        fun `a lead edits the schedule at the moment a person leaves the team, and the person still leaves the rotation`() =
            suspendTest {
                val s = schedule()
                val repository = f.store.schedules
                val racing =
                    object : ScheduleRepository by repository {
                        private var raced = false

                        override suspend fun save(
                            schedule: Schedule,
                            expectedVersion: Long?,
                        ) {
                            if (!raced) {
                                raced = true
                                repository.save(s.copy(name = "Renamed", version = s.version + 1), s.version)
                            }
                            repository.save(schedule, expectedVersion)
                        }
                    }
                OnCallService(racing, f.store.overrides, identity, f.directory, f.events, f.clock)
                    .membershipRemoved(f.team.id, f.memberUser.id)
                val after = asCaller(f.viewer) { onCallQ.schedule(s.id) }
                assertEquals("Renamed", after.name)
                assertEquals(setOf(f.teamAdminUser.id), after.participants)
            }

        @Test
        fun `the database is busy for a moment while a person leaves the team, and the person still leaves every rotation`() =
            suspendTest {
                val first = schedule()
                val second = schedule()
                val cover =
                    asCaller(f.lead) {
                        oncall
                            .createOverride(
                                OverrideInput(second.id, f.memberUser.id, now.plus(Duration.ofDays(1)), now.plus(Duration.ofDays(2))),
                            )
                    }
                val repository = f.store.schedules
                val busyOnce =
                    object : ScheduleRepository by repository {
                        private var failed = false

                        override suspend fun save(
                            schedule: Schedule,
                            expectedVersion: Long?,
                        ) {
                            if (!failed) {
                                failed = true
                                throw Unavailable("The database is busy. Try again.")
                            }
                            repository.save(schedule, expectedVersion)
                        }
                    }
                val onCall = OnCallService(busyOnce, f.store.overrides, identity, f.directory, f.events, f.clock)
                val people =
                    IdentityService(
                        f.store.users,
                        f.directory,
                        beans.getBean(AgentIdentityLookup::class.java),
                        beans.getBean(DelegationTokens::class.java),
                        f.clock,
                        beans.getBean(AppSettings::class.java),
                        f.policy,
                        beans.getBean(AuditTrail::class.java),
                        onCall,
                        beans.getBean(GroupSync::class.java),
                    )
                asCaller(f.lead) { people.setTeamMember(f.team.id, f.memberUser.id, null) }
                assertTrue(
                    f.team.id !in
                        f.store.users
                            .get(f.memberUser.id)!!
                            .teams,
                    "the person left the team",
                )
                for (s in listOf(first, second)) {
                    assertEquals(setOf(f.teamAdminUser.id), asCaller(f.viewer) { onCallQ.schedule(s.id) }.participants)
                }
                assertNull(f.store.overrides.get(cover.override.id), "the future override ends")
                eventually { f.auditSink.records.any { it.action == "team_member.removed" && it.target?.id == f.memberUser.id.toString() } }
            }

        @Test
        fun `a lead moves the schedule to another team of a person at the moment they leave the first team, and they stay on call`() =
            suspendTest {
                asCaller(f.admin) { identity.setTeamMember(f.other.id, f.memberUser.id, TeamRole.MEMBER) }
                val s = asCaller(f.admin) { oncall.create(ScheduleInput(listOf(f.team.id), "Primary", "UTC", rotation(f.memberUser.id))) }
                val repository = f.store.schedules
                val racing =
                    object : ScheduleRepository by repository {
                        private var raced = false

                        override suspend fun save(
                            schedule: Schedule,
                            expectedVersion: Long?,
                        ) {
                            if (!raced) {
                                raced = true
                                repository.save(s.copy(teamIds = listOf(f.other.id), version = s.version + 1), s.version)
                            }
                            repository.save(schedule, expectedVersion)
                        }
                    }
                OnCallService(racing, f.store.overrides, identity, f.directory, f.events, f.clock)
                    .membershipRemoved(f.team.id, f.memberUser.id)
                val after = asCaller(f.viewer) { onCallQ.schedule(s.id) }
                assertEquals(listOf(f.other.id), after.teamIds)
                assertEquals(setOf(f.memberUser.id), after.participants)
            }

        @Test
        fun `a lead shares the schedule with another team of a person who leaves the first team at that moment, and the cover stays`() =
            suspendTest {
                asCaller(f.admin) { identity.setTeamMember(f.other.id, f.memberUser.id, TeamRole.MEMBER) }
                val s = asCaller(f.admin) { oncall.create(ScheduleInput(listOf(f.team.id), "Primary", "UTC", rotation(f.memberUser.id))) }
                val cover =
                    asCaller(f.admin) {
                        oncall
                            .createOverride(
                                OverrideInput(s.id, f.memberUser.id, now.plus(Duration.ofDays(1)), now.plus(Duration.ofDays(2))),
                            )
                    }
                val repository = f.store.schedules
                val racing =
                    object : ScheduleRepository by repository {
                        private var raced = false

                        override suspend fun save(
                            schedule: Schedule,
                            expectedVersion: Long?,
                        ) {
                            if (!raced) {
                                raced = true
                                repository.save(s.copy(teamIds = listOf(f.team.id, f.other.id), version = s.version + 1), s.version)
                            }
                            repository.save(schedule, expectedVersion)
                        }
                    }
                OnCallService(racing, f.store.overrides, identity, f.directory, f.events, f.clock)
                    .membershipRemoved(f.team.id, f.memberUser.id)
                val after = asCaller(f.viewer) { onCallQ.schedule(s.id) }
                assertEquals(listOf(f.team.id, f.other.id), after.teamIds)
                assertEquals(setOf(f.memberUser.id), after.participants)
                assertEquals(cover.override, f.store.overrides.get(cover.override.id))
            }

        @Test
        fun `each step of the cleanup finds the database busy for a moment, and the person still leaves the rotation and the cover`() =
            suspendTest {
                val s = schedule()
                val cover =
                    asCaller(f.lead) {
                        oncall
                            .createOverride(
                                OverrideInput(s.id, f.memberUser.id, now.plus(Duration.ofDays(1)), now.plus(Duration.ofDays(2))),
                            )
                    }
                val busy = mutableSetOf<String>()

                fun busyOnce(step: String) {
                    if (busy.add(step)) throw Unavailable("The database is busy. Try again.")
                }
                val people =
                    object : Identity by identity {
                        override suspend fun byIds(ids: Collection<UUID>) = busyOnce("people").let { identity.byIds(ids) }
                    }
                val schedules =
                    object : ScheduleRepository by f.store.schedules {
                        override suspend fun byTeam(teamId: UUID) = busyOnce("schedules").let { f.store.schedules.byTeam(teamId) }

                        override suspend fun get(id: UUID) = busyOnce("schedule").let { f.store.schedules.get(id) }
                    }
                val overrides =
                    object : OverrideRepository by f.store.overrides {
                        override suspend fun endingAfter(
                            teamId: UUID,
                            userId: UUID,
                            after: Instant,
                        ) = busyOnce("overrides").let { f.store.overrides.endingAfter(teamId, userId, after) }

                        override suspend fun delete(id: UUID) = busyOnce("override").let { f.store.overrides.delete(id) }
                    }
                OnCallService(schedules, overrides, people, f.directory, f.events, f.clock).membershipRemoved(f.team.id, f.memberUser.id)
                assertEquals(setOf("people", "schedules", "schedule", "overrides", "override"), busy)
                assertEquals(setOf(f.teamAdminUser.id), asCaller(f.viewer) { onCallQ.schedule(s.id) }.participants)
                assertNull(f.store.overrides.get(cover.override.id))
            }

        @Test
        fun `one schedule and one cover cannot be saved while a person leaves the team, and the person still leaves the others`() =
            suspendTest {
                val stuck = schedule()
                val second = schedule()
                val (stuckCover, cover) =
                    listOf(1L, 3L).map {
                        asCaller(f.lead) {
                            oncall.createOverride(
                                OverrideInput(second.id, f.memberUser.id, now.plus(Duration.ofDays(it)), now.plus(Duration.ofDays(it + 1))),
                            )
                        }
                    }
                val schedules =
                    object : ScheduleRepository by f.store.schedules {
                        override suspend fun save(
                            schedule: Schedule,
                            expectedVersion: Long?,
                        ) {
                            if (schedule.id == stuck.id) throw Unavailable("The database is busy. Try again.")
                            f.store.schedules.save(schedule, expectedVersion)
                        }
                    }
                val overrides =
                    object : OverrideRepository by f.store.overrides {
                        override suspend fun delete(id: UUID) {
                            check(id != stuckCover.override.id) { "The row is damaged" }
                            f.store.overrides.delete(id)
                        }
                    }
                OnCallService(schedules, overrides, identity, f.directory, f.events, f.clock).membershipRemoved(f.team.id, f.memberUser.id)
                assertEquals(setOf(f.teamAdminUser.id), asCaller(f.viewer) { onCallQ.schedule(second.id) }.participants)
                assertNull(f.store.overrides.get(cover.override.id))
            }

        @Test
        fun `a cancelled request stops the cleanup of the rotations at once`() =
            suspendTest {
                schedule()
                schedule()
                var saves = 0
                val schedules =
                    object : ScheduleRepository by f.store.schedules {
                        override suspend fun save(
                            schedule: Schedule,
                            expectedVersion: Long?,
                        ) {
                            saves++
                            throw CancellationException("The request is cancelled")
                        }
                    }
                assertFailsWith<CancellationException> {
                    OnCallService(schedules, f.store.overrides, identity, f.directory, f.events, f.clock)
                        .membershipRemoved(f.team.id, f.memberUser.id)
                }
                assertEquals(1, saves)
            }

        @Test
        fun `a night rotation takes over from the day rotation inside its window`() =
            suspendTest {
                val day = now.truncatedTo(ChronoUnit.DAYS).minus(Duration.ofDays(1))
                val nights =
                    ScheduleRotation(
                        "Nights",
                        day,
                        participants = listOf(f.memberUser.id),
                        windows = listOf(DailyWindow(LocalTime.of(20, 0), LocalTime.of(8, 0))),
                    )
                val s =
                    asCaller(f.lead) {
                        oncall.create(
                            ScheduleInput(
                                listOf(f.team.id),
                                "Follow the sun",
                                "UTC",
                                rotation(f.teamAdminUser.id, start = day) + nights,
                            ),
                        )
                    }
                val tonight = now.truncatedTo(ChronoUnit.DAYS).plus(Duration.ofHours(22))
                assertEquals(f.memberUser.id, oncall.onCallFor(s.id, tonight))
                assertEquals(f.teamAdminUser.id, oncall.onCallFor(s.id, tonight.plus(Duration.ofHours(12))))
                val periods =
                    asCaller(f.viewer) { oncall.periods(s.id, tonight.minus(Duration.ofHours(4)), tonight.plus(Duration.ofHours(12))) }
                assertEquals(listOf(0, 1, 0), periods.map { it.rotation })
                assertEquals(tonight.plus(Duration.ofHours(10)), periods[1].endsAt)
            }

        @Test
        fun `the period window is limited`() =
            suspendTest {
                val s = schedule()
                assertFailsWith<Invalid> { asCaller(f.viewer) { oncall.periods(s.id, now, now.plus(Duration.ofDays(94))) } }
                assertFailsWith<Invalid> { asCaller(f.viewer) { oncall.periods(s.id, now, now) } }
                assertEquals(2, asCaller(f.viewer) { oncall.periods(s.id, now, now.plus(Duration.ofDays(7))) }.size)
            }
    }
