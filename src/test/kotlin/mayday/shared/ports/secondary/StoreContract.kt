package mayday.shared.ports.secondary

import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertStatus
import mayday.directory.domain.model.Team
import mayday.identity.domain.model.TokenScope
import mayday.identity.domain.model.User
import mayday.incidents.domain.model.EntryKind
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.TimelineEntry
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingValue
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.reporting.domain.model.AlertCount
import mayday.reporting.ports.secondary.ReportSource
import mayday.suspendTest
import mayday.agents.ports.secondary.ConfigRepository
import mayday.agents.ports.secondary.RunRepository
import mayday.alerting.ports.secondary.AlertRepository
import mayday.alerting.ports.primary.Alerts
import mayday.directory.ports.primary.Directory
import mayday.directory.ports.secondary.TeamRepository
import mayday.escalation.ports.secondary.EscalationPolicyRepository
import mayday.escalation.ports.secondary.EscalationRepository
import mayday.agents.ports.secondary.AgentRepository
import mayday.agents.domain.model.AgentConfig
import mayday.agents.domain.model.AgentKind
import mayday.identity.ports.secondary.UserRepository
import mayday.incidents.ports.secondary.IncidentRepository
import mayday.incidents.ports.secondary.TimelineRepository
import mayday.oncall.ports.secondary.OverrideRepository
import mayday.oncall.ports.secondary.ScheduleRepository
import mayday.policy.ports.secondary.SettingRepository
import mayday.identity.ports.secondary.GroupRepository
import mayday.runbooks.ports.secondary.RunbookRepository
import org.springframework.beans.factory.annotation.Autowired
import mayday.alerting.domain.model.AlertSignal
import mayday.escalation.domain.model.Escalation
import mayday.escalation.domain.model.EscalationLevel
import mayday.escalation.domain.model.EscalationPage
import mayday.escalation.domain.model.EscalationPolicy
import mayday.escalation.domain.model.EscalationStatus
import mayday.escalation.domain.model.EscalationTarget
import mayday.escalation.domain.model.TargetKind
import mayday.identity.domain.model.DirectoryGroup
import mayday.identity.domain.model.Principal
import mayday.identity.domain.model.TeamRole
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.ShiftUnit
import mayday.runbooks.domain.model.AlertMatch
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.model.RunbookStatus
import mayday.shared.domain.model.ActorKind

/**
 * Contract for every storage adapter. An adapter is correct when it passes this suite.
 * Subclasses select the adapter and start each test on an empty store.
 */
abstract class StoreContract {
    @Autowired private lateinit var teams: TeamRepository
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var agentStore: AgentRepository
    @Autowired private lateinit var settings: SettingRepository
    @Autowired private lateinit var incidents: IncidentRepository
    @Autowired private lateinit var timeline: TimelineRepository
    @Autowired private lateinit var alerts: AlertRepository
    @Autowired private lateinit var runs: RunRepository
    @Autowired private lateinit var config: ConfigRepository
    @Autowired private lateinit var schedules: ScheduleRepository
    @Autowired private lateinit var overrides: OverrideRepository
    @Autowired private lateinit var escalationPolicies: EscalationPolicyRepository
    @Autowired private lateinit var escalations: EscalationRepository
    @Autowired private lateinit var groups: GroupRepository
    @Autowired private lateinit var runbooks: RunbookRepository
    @Autowired private lateinit var reports: ReportSource
    @Autowired private lateinit var directory: Directory
    @Autowired private lateinit var alertService: Alerts
    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    private fun incident(number: Long, status: IncidentStatus = IncidentStatus.INVESTIGATING, sev: Severity = Severity.SEV2,
                         teams: List<String> = listOf("t1"), title: String = "Incident $number", at: Instant = now) =
        Incident(Ids.new(), number, "INC-$number", title, severity = sev, status = status, teamIds = teams, reportedAt = at,
            createdBy = Actor.system, createdAt = at, updatedAt = at)

    @Test
    fun `incident numbers increase monotonically and are never reused`() = suspendTest {
        val a = incidents.nextNumber(); val b = incidents.nextNumber(); val c = incidents.nextNumber()
        assertTrue(a < b && b < c)
    }

    @Test
    fun `incident round trip by id and number`() = suspendTest {
        val i = incident(incidents.nextNumber())
        incidents.save(i, null)
        assertEquals(i, incidents.get(i.id))
        assertEquals(i, incidents.byNumber(i.number))
        assertNull(incidents.get("missing"))
    }

    @Test
    fun `incident save enforces optimistic concurrency`() = suspendTest {
        val i = incident(incidents.nextNumber())
        incidents.save(i, null)
        assertFailsWith<Conflict> { incidents.save(i, null) }
        val v2 = i.copy(title = "changed", version = 2)
        incidents.save(v2, 1)
        assertFailsWith<Conflict> { incidents.save(i.copy(title = "stale", version = 2), 1) }
        assertEquals("changed", incidents.get(i.id)!!.title)
    }

    @Test
    fun `incident list is newest first, filtered and paginated`() = suspendTest {
        repeat(7) { n ->
            val num = incidents.nextNumber()
            incidents.save(incident(num, status = if (n % 2 == 0) IncidentStatus.RESOLVED else IncidentStatus.INVESTIGATING,
                sev = if (n < 3) Severity.SEV1 else Severity.SEV3, teams = listOf(if (n % 3 == 0) "a" else "b"), title = "Database $n"), null)
        }
        val first = incidents.list(IncidentFilter(), null, 3)
        assertEquals(3, first.items.size)
        assertNotNull(first.nextCursor)
        assertTrue(first.items.zipWithNext().all { (x, y) -> x.number > y.number })
        val second = incidents.list(IncidentFilter(), first.nextCursor, 3)
        assertTrue(second.items.first().number < first.items.last().number)
        val all = mutableListOf<Incident>()
        var cursor: String? = null
        do {
            val pg = incidents.list(IncidentFilter(), cursor, 2)
            all += pg.items
            cursor = pg.nextCursor
        } while (cursor != null)
        assertEquals(7, all.size)
        assertEquals(3, incidents.list(IncidentFilter(severities = setOf(Severity.SEV1)), null, 50).items.size)
        assertEquals(4, incidents.list(IncidentFilter(statuses = setOf(IncidentStatus.RESOLVED)), null, 50).items.size)
        assertEquals(3, incidents.list(IncidentFilter(teamIds = setOf("a")), null, 50).items.size)
        assertEquals(1, incidents.list(IncidentFilter(query = "database 4"), null, 50).items.size)
    }

    @Test
    fun `incident scan honours the time range`() = suspendTest {
        incidents.save(incident(incidents.nextNumber(), at = now.minus(10, ChronoUnit.DAYS)), null)
        incidents.save(incident(incidents.nextNumber(), at = now.minus(1, ChronoUnit.DAYS)), null)
        val seen = mutableListOf<Incident>()
        reports.incidents(IncidentFilter(from = now.minus(2, ChronoUnit.DAYS), to = now)) { seen += it }
        assertEquals(1, seen.size)
    }

    @Test
    fun `timeline is ordered by event time`() = suspendTest {
        val i = incident(incidents.nextNumber()); incidents.save(i, null)
        val late = TimelineEntry(Ids.new(), i.id, now, EntryKind.NOTE, Actor.system, "late")
        val early = TimelineEntry(Ids.new(), i.id, now.minusSeconds(60), EntryKind.NOTE, Actor.system, "early")
        timeline.append(late); timeline.append(early)
        assertEquals(listOf("early", "late"), timeline.list(i.id).map { it.text })
        assertTrue(timeline.list("other").isEmpty())
    }

    private fun alert(fp: String, at: Instant = now, team: String = "t1", sev: Severity = Severity.SEV3) =
        Alert(Ids.new(), fp, "test", "Alert $fp", severity = sev, teamId = team, firstSeenAt = at, lastSeenAt = at)

    @Test
    fun `alerts by fingerprint return the latest`() = suspendTest {
        val old = alert("fp", now.minusSeconds(3600)).copy(status = AlertStatus.RESOLVED); val new = alert("fp", now)
        alerts.save(old, null); alerts.save(new, null)
        assertEquals(new.id, alerts.latestByFingerprint("t1", "fp")!!.id)
        assertNull(alerts.latestByFingerprint("t1", "none"))
        alerts.save(old.copy(count = 2, version = 2), 1)
        assertEquals(new.id, alerts.latestByFingerprint("t1", "fp")!!.id, "an update of an older alert keeps the latest")
    }

    /** Alertmanager retries and many replicas send one signal several times at once. */
    @Test
    fun `concurrent signals with one fingerprint make one alert and one incident`() = suspendTest {
        val team = directory.createTeam("Ops", "ops-${Ids.new().take(6)}", null)
        val signal = AlertSignal("Disk full", Severity.SEV1, team.id, fingerprint = "race")
        val results = (1..8).map { async(Dispatchers.IO) { runCatching { alertService.ingest(Principal.system, signal) } } }.awaitAll()
        results.forEach { it.getOrThrow() }
        assertEquals(1, results.count { it.getOrThrow().created })
        val alerts = alerts.list(AlertFilter(teamIds = setOf(team.id)), null, 50).items
        assertEquals(1, alerts.size)
        assertEquals(8L, alerts.single().count)
        assertEquals(1, incidents.list(IncidentFilter(teamIds = setOf(team.id)), null, 50).items.size)
    }

    @Test
    fun `a team has at most one open alert for a fingerprint`() = suspendTest {
        val open = alert("one", team = "a")
        alerts.save(open, null)
        assertFailsWith<Conflict> { alerts.save(alert("one", now.plusSeconds(1), team = "a"), null) }
        alerts.save(alert("one", team = "b"), null)
        alerts.save(alert("one", now.minusSeconds(60), team = "a").copy(status = AlertStatus.RESOLVED), null)
        alerts.save(open.copy(status = AlertStatus.RESOLVED, version = 2), 1)
        alerts.save(alert("one", now.plusSeconds(2), team = "a"), null)
    }

    @Test
    fun `alert counts group by team and UTC day with the same filter as the list`() = suspendTest {
        val day = Instant.parse("2026-03-10T12:00:00Z")
        listOf(
            alert("s1", day, team = "a"), alert("s2", day.plusSeconds(3600), team = "a").copy(incidentId = "i1"),
            alert("s3", day.plusSeconds(13 * 3600), team = "a"), alert("s4", day, team = "b", sev = Severity.SEV1),
            alert("s5", day.minusSeconds(86_400 * 30), team = "a"),
        ).forEach { alerts.save(it, null) }
        val counts = reports.alertCounts(AlertFilter(from = day.minusSeconds(86_400), to = day.plusSeconds(86_400)))
        assertEquals(setOf(
            AlertCount("a", java.time.LocalDate.parse("2026-03-10"), 2, 1),
            AlertCount("a", java.time.LocalDate.parse("2026-03-11"), 1, 0),
            AlertCount("b", java.time.LocalDate.parse("2026-03-10"), 1, 0),
        ), counts.toSet())
        assertEquals(listOf(AlertCount("b", java.time.LocalDate.parse("2026-03-10"), 1, 0)),
            reports.alertCounts(AlertFilter(severities = setOf(Severity.SEV1), teamIds = setOf("b"))))
    }

    @Test
    fun `alerts by fingerprint are found per team`() = suspendTest {
        val a = alert("fp", team = "a"); val b = alert("fp", now.minusSeconds(60), team = "b")
        alerts.save(a, null); alerts.save(b, null)
        assertEquals(a.id, alerts.latestByFingerprint("a", "fp")!!.id)
        assertEquals(b.id, alerts.latestByFingerprint("b", "fp")!!.id)
        assertNull(alerts.latestByFingerprint("c", "fp"))
    }

    @Test
    fun `alerts list, filter, paginate and enforce versions`() = suspendTest {
        val items = (0 until 5).map { alert("fp$it", now.minusSeconds(it * 10L), team = if (it < 2) "a" else "b") }
        items.forEach { alerts.save(it, null) }
        val pg = alerts.list(AlertFilter(), null, 2)
        assertEquals(listOf(items[0].id, items[1].id), pg.items.map { it.id })
        val pg2 = alerts.list(AlertFilter(), pg.nextCursor, 2)
        assertEquals(listOf(items[2].id, items[3].id), pg2.items.map { it.id })
        assertEquals(2, alerts.list(AlertFilter(teamIds = setOf("a")), null, 10).items.size)
        val acked = items[0].copy(status = AlertStatus.ACKNOWLEDGED, version = 2)
        alerts.save(acked, 1)
        assertFailsWith<Conflict> { alerts.save(acked.copy(version = 3), 1) }
        assertEquals(1, alerts.list(AlertFilter(statuses = setOf(AlertStatus.ACKNOWLEDGED)), null, 10).items.size)
    }

    @Test
    fun `alerts count exactly with the filter, beyond one page`() = suspendTest {
        val firing = (0 until 130).map { alert("c$it", now.minusSeconds(it.toLong()), team = if (it % 2 == 0) "a" else "b") }
        firing.forEach { alerts.save(it, null) }
        listOf(AlertStatus.ACKNOWLEDGED, AlertStatus.RESOLVED).forEach { s -> alerts.save(alert("x$s", now).copy(status = s), null) }
        assertEquals(130, alerts.count(AlertFilter(statuses = setOf(AlertStatus.FIRING))))
        assertEquals(65, alerts.count(AlertFilter(statuses = setOf(AlertStatus.FIRING), teamIds = setOf("a"))))
        assertEquals(131, alerts.count(AlertFilter(statuses = setOf(AlertStatus.FIRING, AlertStatus.ACKNOWLEDGED))))
        assertEquals(132, alerts.count(AlertFilter()))
        assertEquals(0, alerts.count(AlertFilter(teamIds = setOf("none"))))
    }

    @Test
    fun `users are unique by email and found by external id`() = suspendTest {
        val u = User(Ids.new(), "a@example.com", "A", externalId = "idp|1", createdAt = now)
        users.save(u)
        assertEquals(u, users.byEmail("a@example.com"))
        assertEquals(u, users.byExternalId("idp|1"))
        assertEquals(1, users.count())
        assertFailsWith<Conflict> { users.save(User(Ids.new(), "a@example.com", "B", createdAt = now)) }
        users.save(u.copy(name = "A2"))
        assertEquals("A2", users.get(u.id)!!.name)
    }

    @Test
    fun `users with the agent admin opt-in are found`() = suspendTest {
        val on = User(Ids.new(), "on@example.com", "On", createdAt = now, allowAgentAdmin = true)
        users.save(on)
        users.save(User(Ids.new(), "off@example.com", "Off", createdAt = now))
        assertEquals(listOf(on), users.withAgentAdmin())
        users.save(on.copy(allowAgentAdmin = false))
        assertTrue(users.withAgentAdmin().isEmpty())
    }

    @Test
    fun `users list pages by email`() = suspendTest {
        listOf("c", "a", "d", "b").forEach { users.save(User(Ids.new(), "$it@example.com", it.uppercase(), createdAt = now)) }
        val pg = users.list(null, null, 3)
        assertEquals(listOf("a@example.com", "b@example.com", "c@example.com"), pg.items.map { it.email })
        assertEquals(listOf("d@example.com"), users.list(null, pg.nextCursor, 3).items.map { it.email })
        assertEquals(1, users.list("B", null, 10).items.size)
    }

    @Test
    fun `users by ids returns the known users in any page`() = suspendTest {
        val saved = listOf("e", "f", "g").map { User(Ids.new(), "$it@example.com", it.uppercase(), createdAt = now).also { u -> users.save(u) } }
        val found = users.byIds(listOf(saved[2].id, saved[0].id, "missing"))
        assertEquals(setOf(saved[0].id, saved[2].id), found.map { it.id }.toSet())
        assertTrue(users.byIds(emptyList()).isEmpty())
    }

    @Test
    fun `agents are found by their identity provider client`() = suspendTest {
        val a = AgentConfig(Ids.new(), "Bot", kind = AgentKind.EXTERNAL, actions = setOf(AgentAction.ANALYZE), clientId = "bot-client", createdAt = now, updatedAt = now)
        agentStore.save(a)
        assertEquals(a, agentStore.byClientId("bot-client"))
        assertNull(agentStore.byClientId("other"))
        agentStore.delete(a.id)
        assertNull(agentStore.byClientId("bot-client"))
    }

    @Test
    fun `runs are found by their delegation`() = suspendTest {
        val r = run("a1", now).copy(delegationId = "jti-1", delegatedTokenSealed = "sealed")
        runs.save(r, null)
        assertEquals(r.id, runs.byDelegation("jti-1")?.id)
        assertEquals("sealed", runs.byDelegation("jti-1")?.delegatedTokenSealed)
        assertNull(runs.byDelegation("jti-2"))
    }

    @Test
    fun `settings upsert by scope and key`() = suspendTest {
        val v = SettingValue(Scope.TEAM, "t1", "k", "1", updatedBy = Actor.system, updatedAt = now)
        settings.save(v); settings.save(v.copy(value = "2"))
        assertEquals(listOf("2"), settings.all().map { it.value })
        settings.delete(v.id)
        assertTrue(settings.all().isEmpty())
    }

    @Test
    fun `teams are found by slug`() = suspendTest {
        val t = Team(Ids.new(), "sre", "SRE", createdAt = now)
        teams.save(t)
        assertEquals(t, teams.bySlug("sre"))
        teams.delete(t.id)
        assertNull(teams.get(t.id))
    }

    private fun run(agent: String, at: Instant) = AgentRun(Ids.new(), agent, "A", AgentAction.ANALYZE, SubjectKind.INCIDENT, "s1", "INC-1",
        trigger = RunTrigger.MANUAL, requestedBy = Actor.system, createdAt = at)

    @Test
    fun `claiming runs is atomic and oldest first`() = suspendTest {
        val r1 = run("a1", now.minusSeconds(30)); val r2 = run("a1", now.minusSeconds(20)); val other = run("a2", now)
        listOf(r1, r2, other).forEach { runs.save(it, null) }
        val claimed = runs.claim("a1", 1, now)
        assertEquals(listOf(r1.id), claimed.map { it.id })
        assertEquals(RunStatus.DISPATCHED, runs.get(r1.id)!!.status)
        assertEquals(listOf(r2.id), runs.claim("a1", 5, now).map { it.id })
        assertTrue(runs.claim("a1", 5, now).isEmpty())
        assertEquals(3, runs.active().size)
        assertEquals(3, runs.bySubject("s1").size)
    }

    @Test
    fun `runs that wait for approval or are finished are not active`() = suspendTest {
        val working = run("a1", now); val waiting = run("a1", now).copy(status = RunStatus.AWAITING_APPROVAL, requiresApproval = true)
        val done = run("a1", now).copy(status = RunStatus.REJECTED)
        listOf(working, waiting, done).forEach { runs.save(it, null) }
        assertEquals(listOf(working.id), runs.active().map { it.id })
        assertEquals(RunStatus.AWAITING_APPROVAL, runs.get(waiting.id)!!.status)
        assertTrue(runs.get(waiting.id)!!.requiresApproval)
    }

    @Test
    fun `concurrent claims never hand out a run twice`() = suspendTest {
        repeat(40) { runs.save(run("a1", now.minusSeconds(it.toLong())), null) }
        val got = java.util.concurrent.ConcurrentLinkedQueue<String>()
        (0 until 8).map { launch(Dispatchers.IO) { repeat(10) { runs.claim("a1", 3, now).forEach { got += it.id } } } }.joinAll()
        assertEquals(40, got.size)
        assertEquals(40, got.toSet().size)
    }

    @Test
    fun `llm config round trip`() = suspendTest {
        assertNull(config.llm())
        config.saveLlm(LlmConfig(model = "m", enabled = true))
        assertEquals("m", config.llm()!!.model)
    }

    // ---- on-call ----

    private fun schedule(team: String = "t1") = Schedule(Ids.new(), team, "Primary", "Europe/Berlin", now, 1, ShiftUnit.WEEKS,
        listOf("u1", "u2"), createdAt = now, updatedAt = now)

    @Test
    fun `schedules round trip by team and enforce optimistic concurrency`() = suspendTest {
        val s = schedule()
        schedules.save(s, null)
        schedules.save(schedule("t2"), null)
        assertEquals(s, schedules.get(s.id))
        assertEquals(listOf(s), schedules.byTeam("t1"))
        assertEquals(2, schedules.list().size)
        assertFailsWith<Conflict> { schedules.save(s, null) }
        val v2 = s.copy(name = "Secondary", version = 2)
        schedules.save(v2, 1)
        assertFailsWith<Conflict> { schedules.save(s.copy(name = "stale", version = 2), 1) }
        assertEquals("Secondary", schedules.get(s.id)!!.name)
        schedules.delete(s.id)
        assertNull(schedules.get(s.id))
    }

    @Test
    fun `overrides are found by overlap in creation order and by person`() = suspendTest {
        fun o(start: Long, end: Long, created: Long, user: String = "u1", schedule: String = "s1") = ScheduleOverride(Ids.new(), schedule, "t1", user,
            now.plus(start, ChronoUnit.HOURS), now.plus(end, ChronoUnit.HOURS), "sick", "u9", now.plusSeconds(created))
        val late = o(0, 10, 2); val early = o(5, 8, 1); val outside = o(20, 30, 0); val other = o(0, 10, 0, schedule = "s2"); val bob = o(0, 3, 3, user = "u2")
        listOf(late, early, outside, other, bob).forEach { overrides.save(it) }
        assertEquals(listOf(early, late, bob), overrides.overlapping("s1", now.plus(1, ChronoUnit.HOURS), now.plus(9, ChronoUnit.HOURS)))
        assertEquals(listOf(early, late), overrides.overlapping("s1", now.plus(5, ChronoUnit.HOURS), now.plus(6, ChronoUnit.HOURS)))
        assertTrue(overrides.overlapping("s1", now.plus(10, ChronoUnit.HOURS), now.plus(20, ChronoUnit.HOURS)).isEmpty(), "end and start are exclusive")
        assertEquals(setOf(outside.id), overrides.endingAfter("t1", "u1", now.plus(12, ChronoUnit.HOURS)).map { it.id }.toSet())
        overrides.save(late.copy(endsAt = now.plus(1, ChronoUnit.HOURS)))
        assertEquals(now.plus(1, ChronoUnit.HOURS), overrides.get(late.id)!!.endsAt)
        overrides.delete(early.id)
        assertNull(overrides.get(early.id))
        overrides.deleteBySchedule("s1")
        assertNull(overrides.get(late.id))
        assertNotNull(overrides.get(other.id))
    }

    // ---- teams and groups ----

    @Test
    fun `users are found by team, by group and by SCIM external id`() = suspendTest {
        val a = User(Ids.new(), "a@example.com", "A", teams = mapOf("t1" to TeamRole.ADMIN), idpGroups = setOf("g1"), createdAt = now)
        val b = User(Ids.new(), "b@example.com", "B", teams = mapOf("t2" to TeamRole.MEMBER), scimGroups = setOf("g2"), scimExternalId = "ext-b", createdAt = now)
        val c = User(Ids.new(), "c@example.com", "C", createdAt = now)
        listOf(a, b, c).forEach { users.save(it) }
        assertEquals(listOf(a), users.byTeam("t1"))
        assertEquals(setOf(a.id, b.id), users.withGroups(setOf("g1", "g2", "g3")).map { it.id }.toSet())
        assertEquals(listOf(b), users.withGroups(setOf("g2")))
        assertTrue(users.withGroups(emptySet()).isEmpty())
        assertEquals(b, users.byScimExternalId("ext-b"))
        assertNull(users.byScimExternalId("missing"))
        users.save(a.copy(teams = emptyMap(), idpGroups = emptySet()))
        assertTrue(users.byTeam("t1").isEmpty())
        assertTrue(users.withGroups(setOf("g1")).isEmpty())
    }

    @Test
    fun `teams keep their group links and directory groups round trip`() = suspendTest {
        val t = Team(Ids.new(), "sre", "SRE", createdAt = now, memberGroups = setOf("g1"), ownerGroups = setOf("g1-owners"))
        teams.save(t)
        assertEquals(t, teams.get(t.id))
        val g = DirectoryGroup(Ids.new(), "SRE", "guid-1", now, now)
        groups.save(g)
        assertEquals(g, groups.get(g.id))
        assertEquals(listOf(g), groups.list())
        groups.delete(g.id)
        assertNull(groups.get(g.id))
    }

    // ---- escalation ----

    private fun policy(team: String = "t1") = EscalationPolicy(Ids.new(), team, "Default", "d",
        listOf(EscalationLevel(5, listOf(EscalationTarget(TargetKind.SCHEDULE, "s1"),
            EscalationTarget(TargetKind.USER, "u1")))), 1, true, now, now)

    @Test
    fun `escalation policies round trip by team and enforce optimistic concurrency`() = suspendTest {
        val a = policy()
        escalationPolicies.save(a, null)
        escalationPolicies.save(policy("t2"), null)
        assertEquals(a, escalationPolicies.get(a.id))
        assertEquals(listOf(a), escalationPolicies.byTeam("t1"))
        assertFailsWith<Conflict> { escalationPolicies.save(a, null) }
        escalationPolicies.save(a.copy(name = "Night", version = 2), 1)
        assertFailsWith<Conflict> { escalationPolicies.save(a.copy(name = "stale", version = 2), 1) }
        assertEquals("Night", escalationPolicies.get(a.id)!!.name)
        escalationPolicies.delete(a.id)
        assertNull(escalationPolicies.get(a.id))
    }

    @Test
    fun `runbooks round trip by team with their match and approval and enforce optimistic concurrency`() = suspendTest {
        fun rb(team: String) = Runbook(Ids.new(), team, "Disk full", "1. Delete old logs.",
            AlertMatch("prometheus", mapOf("service" to "db"), "disk-*"), listOf("resolve_alert"),
            createdBy = Actor.system, createdAt = now, updatedAt = now)
        val a = rb("t1")
        runbooks.save(a, null)
        runbooks.save(rb("t2"), null)
        assertEquals(a, runbooks.get(a.id))
        assertEquals(listOf(a), runbooks.byTeam("t1"))
        assertFailsWith<Conflict> { runbooks.save(a, null) }
        val approved = a.copy(status = RunbookStatus.APPROVED, approvedBy = Actor(ActorKind.USER, "u1", "Ana"),
            approvedAt = now, version = 2)
        runbooks.save(approved, 1)
        assertFailsWith<Conflict> { runbooks.save(a.copy(title = "stale", version = 2), 1) }
        assertEquals(approved, runbooks.get(a.id))
        runbooks.delete(a.id)
        assertNull(runbooks.get(a.id))
    }

    @Test
    fun `alerts and runs keep who resolved and the runbook`() = suspendTest {
        val agent = Actor(ActorKind.AGENT, "mayday", "Mayday agent")
        val alert = Alert(Ids.new(), "fp-${Ids.new()}", "prometheus", "Disk", severity = Severity.SEV2,
            status = AlertStatus.RESOLVED, teamId = "t1", firstSeenAt = now, lastSeenAt = now, resolvedAt = now, resolvedBy = agent, resolvedUnderRunbook = "rb1")
        alerts.save(alert, null)
        assertEquals(alert, alerts.get(alert.id))
        val run = AgentRun(Ids.new(), "mayday", "Mayday agent", AgentAction.ANALYZE, SubjectKind.ALERT, alert.id, "Disk",
            trigger = RunTrigger.AUTO, requestedBy = Actor.system, createdAt = now, alertId = alert.id, runbookId = "rb1",
            runbookTitle = "Disk full", raisedAt = now)
        runs.save(run, null)
        assertEquals(run, runs.get(run.id))
    }

    @Test
    fun `due escalations are claimed earliest first and wait for their lease`() = suspendTest {
        fun e(minutes: Long, status: EscalationStatus = EscalationStatus.ACTIVE, policy: String = "p1") =
            Escalation(Ids.new(), "t1", policy, status, 0, 0, now.plus(minutes, ChronoUnit.MINUTES),
                listOf(EscalationPage(now, 1, 0, listOf("u1"))), now, now)
        val late = e(-1); val early = e(-5); val future = e(10); val stopped = e(-9, EscalationStatus.ACKNOWLEDGED); val other = e(-2, policy = "p2")
        listOf(late, early, future, stopped, other).forEach { escalations.save(it, null) }
        assertEquals(early, escalations.get(early.id))
        assertEquals(setOf(late.id, early.id, future.id), escalations.activeByPolicy("p1").map { it.id }.toSet())
        val lease = java.time.Duration.ofSeconds(30)
        val first = escalations.claimDue(now, 1, lease)
        assertEquals(listOf(early.id), first.map { it.id })
        assertEquals(now.plus(lease), first.single().nextAt)
        assertEquals(first.single(), escalations.get(early.id), "the claim is saved")
        assertEquals(listOf(other.id, late.id), escalations.claimDue(now, 10, lease).map { it.id })
        assertEquals(emptyList(), escalations.claimDue(now, 10, lease), "a claimed escalation waits for its lease")
        assertEquals(setOf(early.id, other.id, late.id), escalations.claimDue(now.plus(lease), 10, lease).map { it.id }.toSet())
        val early2 = escalations.get(early.id)!!
        assertFailsWith<Conflict> { escalations.save(early, null) }
        val acked = early2.copy(status = EscalationStatus.ACKNOWLEDGED, nextAt = null, version = early2.version + 1)
        escalations.save(acked, early2.version)
        assertFailsWith<Conflict> { escalations.save(early2.copy(version = early2.version + 1), early2.version) }
        assertEquals(acked, escalations.get(early.id))
        assertEquals(setOf(other.id, late.id), escalations.claimDue(now.plus(lease).plus(lease), 10, lease).map { it.id }.toSet(), "a stopped escalation is not claimed")
    }

    @Test
    fun `concurrent claims never hand out a due escalation twice`() = suspendTest {
        val all = (1..40).map {
            Escalation(Ids.new(), "t1", "p1", EscalationStatus.ACTIVE, 0, 0, now.minusSeconds(it.toLong()), emptyList(), now, now)
        }
        all.forEach { escalations.save(it, null) }
        val claimed = (1..6).map { async(Dispatchers.IO) { escalations.claimDue(now, 10, java.time.Duration.ofSeconds(30)).map { it.id } } }.awaitAll().flatten()
        assertEquals(claimed.size, claimed.toSet().size, "no escalation is claimed twice")
        assertEquals(all.map { it.id }.toSet(), claimed.toSet())
    }
}
