package mayday.oncall.domain.primary

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.AlertQueries
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPolicy
import mayday.oncall.domain.model.EscalationPolicyInput
import mayday.oncall.domain.model.EscalationStatus
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.model.TargetKind
import mayday.oncall.domain.primary.EscalationQueries
import mayday.oncall.domain.primary.Escalations
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.primary.ScheduleQueries
import mayday.oncall.domain.secondary.EscalationPolicyRepository
import mayday.oncall.domain.secondary.Pager
import mayday.oncall.domain.secondary.inmemory.EscalationStoreOutage
import mayday.oncall.domain.secondary.inmemory.RecordingPager
import mayday.oncall.domain.services.EscalationService
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unavailable
import mayday.shared.domain.secondary.inmemory.TestClock
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ComponentTest
class EscalationTest
    @Autowired
    constructor(
        private val clock: TestClock,
        private val f: Fixture,
        private val escalation: Escalations,
        private val escalationQ: EscalationQueries,
        private val alerts: Alerts,
        private val alertsQ: AlertQueries,
        private val incidents: Incidents,
        private val onCall: OnCallSchedules,
        private val onCallQ: ScheduleQueries,
        private val database: EscalationStoreOutage,
    ) {
        private val esc get() = escalation
        private val now get() = clock.instant()

        private suspend fun primary() =
            asCaller(f.lead) {
                onCall.create(
                    ScheduleInput(
                        listOf(f.team.id),
                        "Primary",
                        "UTC",
                        listOf(
                            ScheduleRotation(
                                startsAt = now.minus(Duration.ofDays(1)),
                                participants = listOf(f.teamAdminUser.id, f.memberUser.id),
                            ),
                        ),
                    ),
                )
            }

        private fun schedule(id: UUID) = EscalationTarget(TargetKind.SCHEDULE, id)

        private fun user(id: UUID) = EscalationTarget(TargetKind.USER, id)

        private suspend fun twoLevels(repeat: Int = 0) =
            asCaller(f.lead) {
                esc.create(
                    EscalationPolicyInput(
                        f.team.id,
                        "Default",
                        levels =
                            listOf(
                                EscalationLevel(5, listOf(schedule(primary().id))),
                                EscalationLevel(10, listOf(user(f.memberUser.id))),
                            ),
                        repeat = repeat,
                        teamDefault = true,
                    ),
                )
            }

        private suspend fun fire(
            severity: Severity = Severity.SEV2,
            title: String = "Checkout errors",
        ) = asCaller(f.admin) { alerts.ingest(AlertSignal(title, severity, listOf("checkout"))) }.alert

        @Test
        fun `only team owners create and change escalation policies`() =
            suspendTest {
                val levels = listOf(EscalationLevel(5, listOf(user(f.memberUser.id))))
                assertFailsWith<Forbidden> { asCaller(f.member) { esc.create(EscalationPolicyInput(f.team.id, "Mine", levels = levels)) } }
                assertFailsWith<Forbidden> {
                    asCaller(
                        f.lead,
                    ) { esc.create(EscalationPolicyInput(f.other.id, "Not mine", levels = levels)) }
                }
                val p = asCaller(f.lead) { esc.create(EscalationPolicyInput(f.team.id, "Default", levels = levels)) }
                assertEquals(listOf(p.id), asCaller(f.viewer) { escalationQ.policies(f.team.id) }.map { it.id })
                assertFailsWith<Forbidden> { asCaller(f.member) { esc.delete(p.id) } }
                val renamed = asCaller(f.admin) { esc.update(p.id, EscalationPolicyInput(name = "Renamed", levels = levels), p.version) }
                assertEquals(2, renamed.version)
                assertFailsWith<Conflict> {
                    asCaller(
                        f.lead,
                    ) { esc.update(p.id, EscalationPolicyInput(name = "stale", levels = levels), p.version) }
                }
                asCaller(f.lead) { esc.delete(p.id) }
                assertFailsWith<NotFound> { asCaller(f.viewer) { escalationQ.policy(p.id) } }
            }

        @Test
        fun `policies reject empty levels, bad delays, bad repeats and unknown targets`() =
            suspendTest {
                val ok = listOf(user(f.memberUser.id))

                suspend fun bad(
                    levels: List<EscalationLevel>,
                    repeat: Int = 0,
                ) = assertFailsWith<Invalid> {
                    asCaller(
                        f.lead,
                    ) { esc.create(EscalationPolicyInput(f.team.id, "X", levels = levels, repeat = repeat)) }
                }
                bad(emptyList())
                bad(listOf(EscalationLevel(5, emptyList())))
                bad(listOf(EscalationLevel(0, ok)))
                bad(listOf(EscalationLevel(31, ok)))
                bad(List(11) { EscalationLevel(5, ok) })
                bad(listOf(EscalationLevel(5, ok)), repeat = 10)
                bad(listOf(EscalationLevel(5, listOf(schedule(Ids.new())))))
                bad(listOf(EscalationLevel(5, listOf(user(Ids.new())))))
                bad(listOf(EscalationLevel(5, ok + ok)))
                assertFailsWith<Invalid> {
                    asCaller(
                        f.lead,
                    ) { esc.create(EscalationPolicyInput(f.team.id, " ", levels = listOf(EscalationLevel(5, ok)))) }
                }
            }

        @Test
        fun `a team lead builds a policy of 10 levels with 10 targets each that pages after 1 minute`() =
            suspendTest {
                val people =
                    List(11) { n ->
                        User(Ids.new(), "p$n@example.com", "p$n", OrgRole.MEMBER, createdAt = Instant.now()).also { f.users.save(it) }
                    }.map { user(it.id) }

                suspend fun create(levels: List<EscalationLevel>) =
                    asCaller(f.lead) { esc.create(EscalationPolicyInput(f.team.id, "Wide", levels = levels)) }
                assertEquals(10, create(List(10) { EscalationLevel(1, people.take(10)) }).levels.size)
                assertFailsWith<Invalid> { create(List(11) { EscalationLevel(1, people.take(1)) }) }
                assertFailsWith<Invalid> { create(listOf(EscalationLevel(1, people))) }
            }

        @Test
        fun `a person who was disabled gets no page from an escalation level`() =
            suspendTest {
                val levels = listOf(EscalationLevel(5, listOf(user(f.memberUser.id), user(f.teamAdminUser.id))))
                asCaller(f.lead) { esc.create(EscalationPolicyInput(f.team.id, "Default", levels = levels, teamDefault = true)) }
                asCaller(f.admin) { f.identity.updateUser(f.memberUser.id, disabled = true) }
                assertFailsWith<Invalid> {
                    asCaller(
                        f.lead,
                    ) {
                        esc.create(
                            EscalationPolicyInput(f.team.id, "New", levels = listOf(EscalationLevel(5, listOf(user(f.memberUser.id))))),
                        )
                    }
                }
                fire()
                assertEquals(
                    listOf(f.teamAdminUser.id),
                    f.pager.pages
                        .single()
                        .recipients
                        .map { it.id },
                )
            }

        @Test
        fun `an alert that fires again while paging goes on keeps its escalation level`() =
            suspendTest {
                twoLevels()
                val alert = fire()
                clock.advance(Duration.ofMinutes(5))
                esc.tick()
                asCaller(automaticAgent) { alerts.resolve(alert.id) }
                assertEquals(EscalationStatus.ACTIVE, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
                clock.advance(Duration.ofMinutes(1))
                fire()
                assertEquals(listOf(1, 2), asCaller(f.viewer) { escalationQ.escalation(alert.id) }.pages.map { it.level })
                assertEquals(2, f.pager.pages.size)
            }

        @Test
        fun `an administrator limits the delay that teams can set`() =
            suspendTest {
                asCaller(f.admin) { f.policy.set(Scope.ORG, null, Keys.ESCALATION_MAX_ACK_MINUTES, "15", Enforcement.MINIMUM) }
                val levels = { m: Int -> listOf(EscalationLevel(m, listOf(user(f.memberUser.id)))) }
                assertFailsWith<Invalid> { asCaller(f.lead) { esc.create(EscalationPolicyInput(f.team.id, "Slow", levels = levels(20))) } }
                asCaller(f.lead) { esc.create(EscalationPolicyInput(f.team.id, "Fast", levels = levels(10))) }
                assertFailsWith<DomainException> {
                    asCaller(f.lead) { f.policy.set(Scope.TEAM, f.team.id, Keys.ESCALATION_MAX_ACK_MINUTES, "60", Enforcement.NONE) }
                }
            }

        @Test
        fun `a team has at most one default policy`() =
            suspendTest {
                val levels = listOf(EscalationLevel(5, listOf(user(f.memberUser.id))))
                val a = asCaller(f.lead) { esc.create(EscalationPolicyInput(f.team.id, "A", levels = levels, teamDefault = true)) }
                val b = asCaller(f.lead) { esc.create(EscalationPolicyInput(f.team.id, "B", levels = levels, teamDefault = true)) }
                assertFalse(asCaller(f.viewer) { escalationQ.policy(a.id) }.teamDefault)
                assertTrue(asCaller(f.viewer) { escalationQ.policy(b.id) }.teamDefault)
                assertEquals(b.id, asCaller(f.viewer) { escalationQ.policies(f.team.id) }.first().id)
            }

        @Test
        fun `a colleague edits the old default policy at the moment a lead sets a new one, and the team keeps one default`() =
            suspendTest {
                val levels = listOf(EscalationLevel(5, listOf(user(f.memberUser.id))))
                val a = asCaller(f.lead) { esc.create(EscalationPolicyInput(f.team.id, "A", levels = levels, teamDefault = true)) }
                val repository = f.store.escalationPolicies
                val racing =
                    object : EscalationPolicyRepository by repository {
                        private var raced = false

                        override suspend fun save(
                            policy: EscalationPolicy,
                            expectedVersion: Long?,
                        ) {
                            if (policy.id == a.id && !raced) {
                                raced = true
                                repository.save(a.copy(description = "Edited", version = a.version + 1), a.version)
                            }
                            repository.save(policy, expectedVersion)
                        }
                    }
                val service =
                    EscalationService(
                        racing,
                        f.store.escalations,
                        alertsQ,
                        onCall,
                        f.identity,
                        f.directory,
                        f.policy,
                        f.events,
                        clock,
                        listOf(f.pager),
                    )
                val b = asCaller(f.lead) { service.create(EscalationPolicyInput(f.team.id, "B", levels = levels, teamDefault = true)) }
                val policies = asCaller(f.viewer) { escalationQ.policies(f.team.id) }
                assertEquals(listOf(b.id), policies.filter { it.teamDefault }.map { it.id })
                assertEquals("Edited", policies.single { it.id == a.id }.description)
            }

        @Test
        fun `the database is busy for a moment while a lead sets a new default policy, and the team keeps one default`() =
            suspendTest {
                val levels = listOf(EscalationLevel(5, listOf(user(f.memberUser.id))))
                val a = asCaller(f.lead) { esc.create(EscalationPolicyInput(f.team.id, "A", levels = levels, teamDefault = true)) }
                val repository = f.store.escalationPolicies
                val busy = mutableSetOf<String>()

                fun busyOnce(step: String) {
                    if (busy.add(step)) throw Unavailable("The database is busy. Try again.")
                }
                val busyPolicies =
                    object : EscalationPolicyRepository by repository {
                        override suspend fun byTeam(teamId: UUID) = busyOnce("list").let { repository.byTeam(teamId) }

                        override suspend fun save(
                            policy: EscalationPolicy,
                            expectedVersion: Long?,
                        ) {
                            if (policy.id == a.id) busyOnce("old default")
                            repository.save(policy, expectedVersion)
                        }
                    }
                val service =
                    EscalationService(
                        busyPolicies,
                        f.store.escalations,
                        alertsQ,
                        onCall,
                        f.identity,
                        f.directory,
                        f.policy,
                        f.events,
                        clock,
                        listOf(f.pager),
                    )
                val b = asCaller(f.lead) { service.create(EscalationPolicyInput(f.team.id, "B", levels = levels, teamDefault = true)) }
                assertEquals(setOf("list", "old default"), busy)
                val policies = asCaller(f.viewer) { escalationQ.policies(f.team.id) }
                assertEquals(listOf(b.id), policies.filter { it.teamDefault }.map { it.id })
            }

        @Test
        fun `one tick pages up to 5000 due escalations and the next tick pages the rest`() =
            suspendTest {
                val p = twoLevels()
                val alert = fire()
                val first = f.store.escalations.get(alert.id)!!
                val copies = List(5000) { Ids.new() }
                copies.forEach {
                    f.store.alerts.save(asCaller(f.viewer) { alertsQ.get(alert.id) }.copy(id = it, fingerprint = "$it"), null)
                    f.store.escalations.save(first.copy(id = it), null)
                }
                clock.advance(Duration.ofMinutes(5))
                assertEquals(5000, esc.tick())
                assertEquals(1, esc.tick())
                assertEquals(0, esc.tick())
                val levels =
                    (copies + alert.id).map { id ->
                        f.store.escalations
                            .get(id)!!
                            .pages
                            .map { it.level }
                    }
                assertEquals(setOf(listOf(1, 2)), levels.toSet(), "each escalation of ${p.name} is paged once")
            }

        private val automaticAgent =
            Principal(
                Actor.Agent(Ids.new(), "Mayday agent"),
                null,
                OrgRole.MEMBER,
                setOf(TokenScope.READ, TokenScope.WRITE),
                Ids.new(),
            )

        @Test
        fun `an automatic agent acknowledges an alert and the on-call person is still paged`() =
            suspendTest {
                twoLevels()
                val alert = fire()
                val acked = asCaller(automaticAgent) { alerts.acknowledge(alert.id) }
                assertEquals(AlertStatus.ACKNOWLEDGED, acked.status)
                assertEquals(
                    EscalationStatus.ACTIVE,
                    asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status,
                    "a human must still acknowledge",
                )
                clock.advance(Duration.ofMinutes(5))
                esc.tick()
                assertEquals(
                    listOf(f.memberUser.id),
                    f.pager.pages
                        .last()
                        .recipients
                        .map { it.id },
                    "the next level is paged",
                )
                val human = asCaller(f.member) { alerts.acknowledge(alert.id) }
                assertEquals(f.memberUser.id, human.acknowledgedBy?.id)
                assertEquals(EscalationStatus.ACKNOWLEDGED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
            }

        @Test
        fun `an agent that acts for a person acknowledges for that person`() =
            suspendTest {
                twoLevels()
                val alert = fire()
                val forPerson =
                    Principal(
                        Actor.Agent(Ids.new(), "Mayday agent", onBehalfOf = f.memberUser.id),
                        f.memberUser,
                        OrgRole.MEMBER,
                        Principal.DELEGATED,
                        Ids.new(),
                    )
                asCaller(forPerson) { alerts.acknowledge(alert.id) }
                assertEquals(EscalationStatus.ACKNOWLEDGED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
            }

        @Test
        fun `an automatic agent moves the incident on and the raised alerts keep paging until a human acknowledges`() =
            suspendTest {
                twoLevels()
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                val alertId = inc.alertIds.single()
                val byAgent = asCaller(automaticAgent) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.IDENTIFIED)) }
                assertNull(byAgent.acknowledgedAt, "only a human acknowledges an incident")
                assertEquals(EscalationStatus.ACTIVE, asCaller(f.viewer) { escalationQ.escalation(alertId) }.status)
                val byHuman = asCaller(f.member) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.MONITORING)) }
                assertTrue(byHuman.acknowledgedAt != null)
                assertEquals(f.memberUser.id, asCaller(f.viewer) { alertsQ.get(alertId) }.acknowledgedBy?.id)
                assertEquals(EscalationStatus.ACKNOWLEDGED, asCaller(f.viewer) { escalationQ.escalation(alertId) }.status)
            }

        @Test
        fun `a human confirms the status that an automatic agent set and paging stops`() =
            suspendTest {
                twoLevels()
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                asCaller(automaticAgent) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.IDENTIFIED)) }
                val edited = asCaller(f.member) { incidents.update(inc.id, IncidentPatch(title = "Checkout returns 500")) }
                assertNull(edited.acknowledgedAt, "an edit without a status is no acknowledgement")
                val confirmed = asCaller(f.member) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.IDENTIFIED)) }
                assertTrue(confirmed.acknowledgedAt != null)
                assertEquals(EscalationStatus.ACKNOWLEDGED, asCaller(f.viewer) { escalationQ.escalation(inc.alertIds.single()) }.status)
            }

        @Test
        fun `a team added after only an automatic agent acknowledged is paged`() =
            suspendTest {
                twoLevels()
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Payments slow", severity = Severity.SEV2, teamIds = listOf(f.other.id))) }
                asCaller(automaticAgent) { alerts.acknowledge(inc.alertIds.single()) }
                asCaller(automaticAgent) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.IDENTIFIED)) }
                val next = asCaller(f.member) { incidents.update(inc.id, IncidentPatch(teamIds = listOf(f.other.id, f.team.id))) }
                assertEquals(2, next.alertIds.size)
                assertEquals(
                    listOf(f.teamAdminUser.id),
                    f.pager.pages
                        .single()
                        .recipients
                        .map { it.id },
                )
            }

        @Test
        fun `raised alerts stop paging when the incident is acknowledged and resolve with it`() =
            suspendTest {
                twoLevels()
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                val alertId = inc.alertIds.single()
                asCaller(f.member) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.IDENTIFIED)) }
                assertEquals(AlertStatus.ACKNOWLEDGED, asCaller(f.viewer) { alertsQ.get(alertId) }.status)
                assertEquals(EscalationStatus.ACKNOWLEDGED, asCaller(f.viewer) { escalationQ.escalation(alertId) }.status)
                clock.advance(Duration.ofHours(1))
                esc.tick()
                assertEquals(1, f.pager.pages.size)
                asCaller(f.member) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.RESOLVED)) }
                assertEquals(AlertStatus.RESOLVED, asCaller(f.viewer) { alertsQ.get(alertId) }.status)
            }

        @Test
        fun `a team added before anybody acknowledges is paged`() =
            suspendTest {
                twoLevels()
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Payments slow", severity = Severity.SEV2, teamIds = listOf(f.other.id))) }
                assertTrue(f.pager.pages.isEmpty(), "SRE has no escalation policy")
                val next = asCaller(f.member) { incidents.update(inc.id, IncidentPatch(teamIds = listOf(f.other.id, f.team.id))) }
                assertEquals(EscalationStatus.ACTIVE, asCaller(f.viewer) { escalationQ.escalation(next.alertIds.last()) }.status)
                assertEquals(
                    listOf(f.teamAdminUser.id),
                    f.pager.pages
                        .single()
                        .recipients
                        .map { it.id },
                )
            }

        @Test
        fun `a declared incident pages the person on call through its raised alert`() =
            suspendTest {
                twoLevels()
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                val e = asCaller(f.viewer) { escalationQ.escalation(inc.alertIds.single()) }
                assertEquals(EscalationStatus.ACTIVE, e.status)
                assertEquals(
                    listOf(f.teamAdminUser.id),
                    f.pager.pages
                        .single()
                        .recipients
                        .map { it.id },
                )
            }

        @Test
        fun `a new alert pages the person on call and escalates when nobody acknowledges`() =
            suspendTest {
                val p = twoLevels()
                val alert = fire()
                val e = asCaller(f.viewer) { escalationQ.escalation(alert.id) }
                assertEquals(EscalationStatus.ACTIVE, e.status)
                assertEquals(p.id, e.policyId)
                assertEquals(listOf(f.teamAdminUser.id), e.pages.single().userIds)
                assertEquals(now.plus(Duration.ofMinutes(5)), e.nextAt)
                assertEquals(
                    listOf(f.teamAdminUser.id),
                    f.pager.pages
                        .single()
                        .recipients
                        .map { it.id },
                )
                clock.advance(Duration.ofMinutes(4))
                esc.tick()
                assertEquals(1, f.pager.pages.size)
                clock.advance(Duration.ofMinutes(1))
                esc.tick()
                assertEquals(
                    listOf(f.memberUser.id),
                    f.pager.pages
                        .last()
                        .recipients
                        .map { it.id },
                )
                assertEquals(
                    2,
                    f.pager.pages
                        .last()
                        .level,
                )

                asCaller(f.member) { alerts.acknowledge(alert.id) }
                assertEquals(EscalationStatus.ACKNOWLEDGED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
                clock.advance(Duration.ofHours(1))
                esc.tick()
                assertEquals(2, f.pager.pages.size)
            }

        @Test
        fun `an override on the schedule gets the page`() =
            suspendTest {
                twoLevels()
                val s = asCaller(f.viewer) { onCallQ.schedules(f.team.id) }.single()
                asCaller(
                    f.member,
                ) { onCall.createOverride(OverrideInput(s.id, f.memberUser.id, now, now.plus(Duration.ofHours(4)), "Lead is sick")) }
                fire()
                assertEquals(
                    listOf(f.memberUser.id),
                    f.pager.pages
                        .single()
                        .recipients
                        .map { it.id },
                )
            }

        @Test
        fun `after the last level the policy repeats and then is exhausted`() =
            suspendTest {
                twoLevels(repeat = 1)
                val alert = fire()
                repeat(3) {
                    clock.advance(Duration.ofMinutes(10))
                    esc.tick()
                }
                val e = asCaller(f.viewer) { escalationQ.escalation(alert.id) }
                assertEquals(EscalationStatus.ACTIVE, e.status)
                assertEquals(listOf(1 to 0, 2 to 0, 1 to 1, 2 to 1), e.pages.map { it.level to it.cycle })
                clock.advance(Duration.ofMinutes(10))
                esc.tick()
                assertEquals(EscalationStatus.EXHAUSTED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
                assertNull(asCaller(f.viewer) { escalationQ.escalation(alert.id) }.nextAt)
                assertEquals(4, f.pager.pages.size)
            }

        @Test
        fun `alerts below the paging severity page nobody`() =
            suspendTest {
                twoLevels()
                val alert = fire(Severity.SEV5)
                assertFailsWith<NotFound> { asCaller(f.viewer) { escalationQ.escalation(alert.id) } }
                asCaller(f.lead) { f.policy.set(Scope.TEAM, f.team.id, Keys.ESCALATION_MIN_SEVERITY, "NONE", Enforcement.NONE) }
                assertFailsWith<NotFound> { asCaller(f.viewer) { escalationQ.escalation(fire(Severity.SEV1, "Down").id) } }
                assertTrue(f.pager.pages.isEmpty())
            }

        @Test
        fun `a minor alert pages nobody, and the same alert pages the person on call when it fires again as critical`() =
            suspendTest {
                twoLevels()
                val minor = fire(Severity.SEV4)
                assertTrue(f.pager.pages.isEmpty())
                val critical = fire(Severity.SEV1)
                assertEquals(minor.id to Severity.SEV1, critical.id to critical.severity)
                val paged =
                    f.pager.pages
                        .flatMap { it.recipients }
                        .map { it.id }
                assertEquals(listOf(f.teamAdminUser.id), paged)
            }

        @Test
        fun `a person acknowledged a minor alert, and nobody is paged when it becomes critical`() =
            suspendTest {
                twoLevels()
                val minor = fire(Severity.SEV4)
                asCaller(f.member) { alerts.acknowledge(minor.id) }
                assertEquals(Severity.SEV1, fire(Severity.SEV1).severity)
                assertTrue(f.pager.pages.isEmpty())
            }

        @Test
        fun `a person escalated a minor alert, and the person on call gets no second page when it becomes critical`() =
            suspendTest {
                twoLevels()
                val minor = fire(Severity.SEV4)
                asCaller(f.member) { esc.escalateNow(minor.id) }
                assertEquals(Severity.SEV1, fire(Severity.SEV1).severity)
                assertEquals(listOf(1), f.pager.pages.map { it.level })
            }

        @Test
        fun `an alert paged every level, and it does not start again at the first level when it becomes critical`() =
            suspendTest {
                twoLevels()
                val alert = fire(Severity.SEV3)
                repeat(2) {
                    clock.advance(Duration.ofMinutes(10))
                    esc.tick()
                }
                assertEquals(EscalationStatus.EXHAUSTED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
                assertEquals(Severity.SEV1, fire(Severity.SEV1).severity)
                assertEquals(listOf(1, 2), f.pager.pages.map { it.level })
            }

        @Test
        fun `a level that reaches nobody moves to the next level on the next tick`() =
            suspendTest {
                val empty =
                    asCaller(
                        f.lead,
                    ) { onCall.create(ScheduleInput(listOf(f.team.id), "Empty", rotations = listOf(ScheduleRotation(startsAt = now)))) }
                asCaller(f.lead) {
                    esc.create(
                        EscalationPolicyInput(
                            f.team.id,
                            "Default",
                            teamDefault = true,
                            levels =
                                listOf(
                                    EscalationLevel(30, listOf(schedule(empty.id))),
                                    EscalationLevel(30, listOf(user(f.teamAdminUser.id))),
                                ),
                        ),
                    )
                }
                val alert = fire()
                assertTrue(f.pager.pages.isEmpty())
                assertEquals(now, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.nextAt)
                esc.tick()
                assertEquals(
                    listOf(f.teamAdminUser.id),
                    f.pager.pages
                        .single()
                        .recipients
                        .map { it.id },
                )
            }

        @Test
        fun `responders escalate now, viewers cannot, and only firing alerts escalate`() =
            suspendTest {
                twoLevels()
                val alert = fire()
                assertFailsWith<Forbidden> { asCaller(f.viewer) { esc.escalateNow(alert.id) } }
                val e = asCaller(f.member) { esc.escalateNow(alert.id) }
                assertEquals(2, e.pages.last().level)
                assertTrue(e.pages.last().manual)
                assertTrue(
                    f.pager.pages
                        .last()
                        .manual,
                )
                asCaller(f.member) { alerts.resolve(alert.id) }
                assertEquals(EscalationStatus.RESOLVED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
                assertFailsWith<Invalid> { asCaller(f.member) { esc.escalateNow(alert.id) } }
            }

        @Test
        fun `a responder escalates an alert that has 100 pages and its history keeps the first page`() =
            suspendTest {
                twoLevels()
                val alert = fire()
                val e = f.store.escalations.get(alert.id)!!
                val pages = List(100) { e.pages.single().copy(at = now.minusSeconds(100L - it)) }
                f.store.escalations.save(e.copy(pages = pages, version = e.version + 1), e.version)
                val next = asCaller(f.member) { esc.escalateNow(alert.id) }
                assertEquals(pages, next.pages.dropLast(1))
                assertEquals(2, next.pages.last().level)
            }

        @Test
        fun `escalate now starts the default policy for an alert below the paging severity`() =
            suspendTest {
                twoLevels()
                val alert = fire(Severity.SEV5)
                val e = asCaller(f.member) { esc.escalateNow(alert.id) }
                assertEquals(listOf(f.teamAdminUser.id), e.pages.single().userIds)
            }

        @Test
        fun `a reopened alert starts again at level 1 and keeps the history`() =
            suspendTest {
                twoLevels()
                val alert = fire()
                clock.advance(Duration.ofMinutes(5))
                esc.tick()
                asCaller(f.member) { alerts.resolve(alert.id) }
                clock.advance(Duration.ofMinutes(1))
                fire()
                val e = asCaller(f.viewer) { escalationQ.escalation(alert.id) }
                assertEquals(EscalationStatus.ACTIVE, e.status)
                assertEquals(0, e.level)
                assertEquals(listOf(1, 2, 1), e.pages.map { it.level })
            }

        @Test
        fun `a policy that paged stays, so its escalations keep their policy`() =
            suspendTest {
                val p = twoLevels()
                val alert = fire()
                assertFailsWith<Conflict> { asCaller(f.lead) { esc.delete(p.id) } }
                assertEquals(EscalationStatus.ACTIVE, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
                assertEquals(p.id, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.policyId)
            }

        @Test
        fun `parallel ticks send each page once`() =
            suspendTest {
                twoLevels()
                val alert = fire()
                clock.advance(Duration.ofMinutes(5))
                List(8) { async(Dispatchers.Default) { esc.tick() } }.awaitAll()
                assertEquals(listOf(1, 2), f.pager.pages.map { it.level })
                assertEquals(2, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.pages.size)
            }

        @Test
        fun `one of two page channels fails, the other one still delivers, and the page is marked failed`() =
            suspendTest {
                val second = RecordingPager()
                val broken = Pager { throw IllegalStateException("The channel is down") }
                val service =
                    EscalationService(
                        f.store.escalationPolicies,
                        f.store.escalations,
                        alertsQ,
                        onCall,
                        f.identity,
                        f.directory,
                        f.policy,
                        f.events,
                        clock,
                        listOf(broken, second),
                    )
                twoLevels()
                val alert = fire()
                clock.advance(Duration.ofMinutes(5))
                service.tick()
                assertEquals(listOf(alert.id to 2), second.pages.map { it.alertId to it.level })
                val pages = asCaller(f.viewer) { escalationQ.escalation(alert.id) }.pages
                assertEquals(listOf(1 to false, 2 to true), pages.map { it.level to it.failed })
            }

        @Test
        fun `a page that the pager cannot deliver is marked failed and announced`() =
            suspendTest {
                twoLevels()
                val events = java.util.concurrent.CopyOnWriteArrayList<DomainEvent>()
                f.events.subscribe { events += it }
                f.pager.fail = true
                val a = fire()
                assertEquals(listOf(true), asCaller(f.viewer) { escalationQ.escalation(a.id) }.pages.map { it.failed })
                assertTrue(events.any { it.type == "alert.page_failed" && it.subjectId == a.id && it.data["level"] == "1" })
                f.pager.fail = false
                clock.advance(Duration.ofMinutes(6))
                esc.tick()
                assertEquals(
                    listOf(true, false),
                    asCaller(f.viewer) {
                        escalationQ.escalation(a.id)
                    }.pages.map { it.failed },
                    "the next level is paged on time",
                )
            }

        @Test
        fun `the database is busy for a moment when an alert fires, and the person on call is paged at once`() =
            suspendTest {
                twoLevels()
                database.failures.set(1)
                val a = fire()
                assertEquals(listOf(a.id to 1), f.pager.pages.map { it.alertId to it.level })
            }

        @Test
        fun `the database is busy when a minor alert becomes critical, and the person on call is paged at once`() =
            suspendTest {
                twoLevels()
                val a = fire(Severity.SEV4)
                database.failures.set(1)
                assertEquals(a.id, fire(Severity.SEV1).id)
                assertEquals(listOf(a.id to 1), f.pager.pages.map { it.alertId to it.level })
            }

        @Test
        fun `the database is busy when an agent raises a minor alert to a person, and the person on call is paged at once`() =
            suspendTest {
                twoLevels()
                val a = fire(Severity.SEV4)
                assertEquals(emptyList(), f.pager.pages.map { it.alertId })
                database.failures.set(1)
                alerts.raiseToHuman(a.id, Actor.system, "I do not know the cause.")
                assertEquals(listOf(a.id to 1), f.pager.pages.map { it.alertId to it.level })
            }

        @Test
        fun `the database fails while an alert fires, and the person on call is paged 30 seconds after the alert started`() =
            suspendTest {
                twoLevels()
                database.failures.set(Int.MAX_VALUE)
                val a = fire()
                database.failures.set(0)
                clock.advance(Duration.ofSeconds(29))
                assertEquals(0, esc.tick())
                assertEquals(emptyList(), f.pager.pages.map { it.alertId })
                clock.advance(Duration.ofSeconds(1))
                assertEquals(1, esc.tick())
                assertEquals(0, esc.tick(), "one escalation, not one for each tick")
                assertEquals(listOf(a.id to 1), f.pager.pages.map { it.alertId to it.level })
                clock.advance(Duration.ofMinutes(5))
                esc.tick()
                assertEquals(listOf(1, 2), f.pager.pages.map { it.level }, "the escalation goes on as usual")
            }

        @Test
        fun `the database fails while a resolved alert fires again, and the person on call is paged again`() =
            suspendTest {
                twoLevels()
                val a = fire()
                asCaller(f.member) { alerts.resolve(a.id, "Fixed") }
                clock.advance(Duration.ofMinutes(1))
                database.failures.set(Int.MAX_VALUE)
                assertEquals(a.id, fire().id)
                database.failures.set(0)
                clock.advance(Duration.ofSeconds(30))
                esc.tick()
                assertEquals(listOf(a.id to 1, a.id to 1), f.pager.pages.map { it.alertId to it.level })
            }

        @Test
        fun `a lost page starts late for an alert of the last hour and not for an older one`() =
            suspendTest {
                twoLevels()
                database.failures.set(Int.MAX_VALUE)
                fire(title = "Too old")
                clock.advance(Duration.ofSeconds(1))
                val a = fire(title = "One hour old")
                database.failures.set(0)
                clock.advance(Duration.ofHours(1))
                esc.tick()
                assertEquals(listOf(a.id), f.pager.pages.map { it.alertId })
            }

        @Test
        fun `nobody gets a late page for an alert that a person took or that is too minor to page`() =
            suspendTest {
                twoLevels()
                database.failures.set(Int.MAX_VALUE)
                val taken = fire(title = "Taken")
                fire(Severity.SEV4, "Minor")
                database.failures.set(0)
                asCaller(f.member) { alerts.acknowledge(taken.id) }
                clock.advance(Duration.ofMinutes(1))
                assertEquals(0, esc.tick())
                assertEquals(emptyList(), f.pager.pages.map { it.alertId })
            }

        @Test
        fun `a team lead adds the first escalation policy and gets no pages for the alerts that fire already`() =
            suspendTest {
                fire()
                clock.advance(Duration.ofMinutes(1))
                twoLevels()
                esc.tick()
                assertEquals(emptyList(), f.pager.pages.map { it.alertId })
            }

        @Test
        fun `an alert whose escalation ran out of levels is not paged again by the search for lost pages`() =
            suspendTest {
                twoLevels()
                fire()
                clock.advance(Duration.ofMinutes(5))
                esc.tick()
                clock.advance(Duration.ofMinutes(10))
                esc.tick()
                clock.advance(Duration.ofMinutes(1))
                assertEquals(0, esc.tick())
                assertEquals(listOf(1, 2), f.pager.pages.map { it.level })
            }
    }
