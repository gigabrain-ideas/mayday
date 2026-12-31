package mayday.shared.domain.secondary

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.McpServerConfig
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.secondary.AgentRepository
import mayday.agents.domain.secondary.LlmConfigRepository
import mayday.agents.domain.secondary.McpServerRepository
import mayday.agents.domain.secondary.RunRepository
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertDefinition
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.Alerts
import mayday.alerting.domain.secondary.AlertDefinitionRepository
import mayday.alerting.domain.secondary.AlertRepository
import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.secondary.ActivityRepository
import mayday.incidents.domain.model.ActionItem
import mayday.incidents.domain.model.AlertCount
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.Postmortem
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.incidents.domain.secondary.ReportSource
import mayday.oncall.domain.model.DailyWindow
import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPage
import mayday.oncall.domain.model.EscalationPolicy
import mayday.oncall.domain.model.EscalationStatus
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.model.TargetKind
import mayday.oncall.domain.model.UnpagedAlert
import mayday.oncall.domain.primary.EscalationQueries
import mayday.oncall.domain.secondary.EscalationPolicyRepository
import mayday.oncall.domain.secondary.EscalationRepository
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.oncall.domain.secondary.inmemory.RecordingPager
import mayday.organization.domain.model.DirectoryGroup
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.Project
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.OrganizationAdmin
import mayday.organization.domain.primary.asCaller
import mayday.organization.domain.secondary.GroupRepository
import mayday.organization.domain.secondary.ProjectRepository
import mayday.organization.domain.secondary.TeamRepository
import mayday.organization.domain.secondary.UserRepository
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ORG_ID
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingValue
import mayday.policy.domain.secondary.ChangeRequestRepository
import mayday.policy.domain.secondary.SettingRepository
import mayday.runbooks.domain.model.AlertMatch
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.model.RunbookApproval
import mayday.runbooks.domain.model.RunbookStatus
import mayday.runbooks.domain.secondary.RunbookRepository
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.inmemory.TestClock
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    @Autowired private lateinit var timeline: ActivityRepository

    @Autowired private lateinit var alerts: AlertRepository

    @Autowired private lateinit var runs: RunRepository

    @Autowired private lateinit var config: LlmConfigRepository

    @Autowired private lateinit var schedules: ScheduleRepository

    @Autowired private lateinit var overrides: OverrideRepository

    @Autowired private lateinit var escalationPolicies: EscalationPolicyRepository

    @Autowired private lateinit var escalations: EscalationRepository

    @Autowired private lateinit var groups: GroupRepository

    @Autowired private lateinit var runbooks: RunbookRepository

    @Autowired private lateinit var alertDefinitions: AlertDefinitionRepository

    @Autowired private lateinit var reports: ReportSource

    @Autowired private lateinit var organization: OrganizationAdmin

    @Autowired private lateinit var alertService: Alerts

    @Autowired private lateinit var projects: ProjectRepository

    @Autowired private lateinit var changeRequests: ChangeRequestRepository

    @Autowired private lateinit var mcpServers: McpServerRepository

    @Autowired private lateinit var escalationQueries: EscalationQueries

    @Autowired private lateinit var pager: RecordingPager

    @Autowired private lateinit var clock: TestClock
    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    // ---- fixtures: every reference points to a stored row ----

    private suspend fun team(label: String = "team"): UUID =
        Team(Ids.new(), "$label-${Ids.new().toString().takeLast(8)}", label.uppercase(), createdAt = now).also { teams.save(it) }.id

    private suspend fun user(name: String = "U"): UUID =
        User(
            Ids.new(),
            "${name.lowercase()}-${Ids.new().toString().takeLast(8)}@example.com",
            name,
            createdAt = now,
        ).also { users.save(it) }.id

    private suspend fun agent(
        name: String = "A",
        id: UUID = Ids.new(),
    ): UUID =
        Agent(id, name, kind = AgentKind.INTERNAL, actions = setOf(AgentAction.ANALYZE), createdAt = now, updatedAt = now)
            .also {
                agentStore.save(it)
            }.id

    private fun incident(
        number: Long,
        teams: List<UUID>,
        status: IncidentStatus = IncidentStatus.INVESTIGATING,
        sev: Severity = Severity.SEV2,
        title: String = "Incident $number",
        at: Instant = now,
    ) = Incident(
        Ids.new(),
        number,
        "INC-$number",
        title,
        severity = sev,
        status = status,
        teamIds = teams,
        reportedAt = at,
        createdBy = Actor.system,
        createdAt = at,
        updatedAt = at,
    )

    private suspend fun savedIncident(team: UUID): Incident =
        incident(incidents.nextNumber(), listOf(team)).also { incidents.save(it, null) }

    private fun alert(
        fp: String,
        team: UUID,
        at: Instant = now,
        sev: Severity = Severity.SEV3,
    ) = Alert(Ids.new(), fp, "test", "Alert $fp", severity = sev, teamIds = listOf(team), firstSeenAt = at, lastSeenAt = at)

    private fun run(
        agent: UUID,
        subject: Incident,
        at: Instant,
        agentName: String = "A",
    ) = AgentRun(
        Ids.new(),
        agent,
        agentName,
        AgentAction.ANALYZE,
        SubjectKind.INCIDENT,
        subject.id,
        subject.key,
        trigger = RunTrigger.MANUAL,
        requestedBy = Actor.system,
        createdAt = at,
    )

    // ---- incidents ----

    @Test
    fun `incident numbers increase monotonically and are never reused`() =
        suspendTest {
            val a = incidents.nextNumber()
            val b = incidents.nextNumber()
            val c = incidents.nextNumber()
            assertTrue(a < b && b < c)
        }

    @Test
    fun `incident round trip by id and number`() =
        suspendTest {
            val t = team()
            val commander = user("Cora")
            val i =
                incident(incidents.nextNumber(), listOf(t)).copy(
                    commanderId = commander,
                    labels = mapOf("service" to "db"),
                    resolutionNotes = "rolled back",
                    postmortem =
                        Postmortem(
                            summary = "s",
                            actionItems = listOf(ActionItem("canary", "sre", false), ActionItem("alert", done = true)),
                            updatedBy = Actor.User(commander, "Cora"),
                            updatedAt = now,
                        ),
                )
            incidents.save(i, null)
            assertEquals(i, incidents.get(i.id))
            assertEquals(i, incidents.byNumber(i.number))
            assertNull(incidents.get(Ids.new()))
        }

    @Test
    fun `incident save enforces optimistic concurrency`() =
        suspendTest {
            val i = incident(incidents.nextNumber(), listOf(team()))
            incidents.save(i, null)
            assertFailsWith<Conflict> { incidents.save(i, null) }
            val v2 = i.copy(title = "changed", version = 2)
            incidents.save(v2, 1)
            assertFailsWith<Conflict> { incidents.save(i.copy(title = "stale", version = 2), 1) }
            assertEquals("changed", incidents.get(i.id)!!.title)
        }

    @Test
    fun `incident alerts are the alerts that point to it, oldest first`() =
        suspendTest {
            val t = team()
            val i = savedIncident(t)
            val late = alert("late", t, now).copy(incidentId = i.id)
            val early = alert("early", t, now.minusSeconds(60)).copy(incidentId = i.id)
            alerts.save(late, null)
            alerts.save(early, null)
            alerts.save(alert("other", t), null)
            assertEquals(listOf(early.id, late.id), incidents.get(i.id)!!.alertIds)
            incidents.save(incidents.get(i.id)!!.copy(alertIds = emptyList(), version = 2), 1)
            assertEquals(listOf(early.id, late.id), incidents.get(i.id)!!.alertIds, "an incident save does not change its alerts")
        }

    @Test
    fun `incident list is newest first, filtered and paginated`() =
        suspendTest {
            val a = team("a")
            val b = team("b")
            repeat(7) { n ->
                val num = incidents.nextNumber()
                incidents.save(
                    incident(
                        num,
                        listOf(
                            if (n % 3 ==
                                0
                            ) {
                                a
                            } else {
                                b
                            },
                        ),
                        if (n % 2 == 0) IncidentStatus.RESOLVED else IncidentStatus.INVESTIGATING,
                        if (n < 3) Severity.SEV1 else Severity.SEV3,
                        "Database $n",
                    ),
                    null,
                )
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
            assertEquals(3, incidents.list(IncidentFilter(teamIds = setOf(a)), null, 50).items.size)
            assertEquals(0, incidents.list(IncidentFilter(teamIds = setOf(Ids.new())), null, 50).items.size)
            assertEquals(1, incidents.list(IncidentFilter(query = "database 4"), null, 50).items.size)
            assertEquals(1, incidents.list(IncidentFilter(query = all.last().key), null, 50).items.size)
        }

    @Test
    fun `a responder finds an incident by any part of its key and title as the list shows them, in any case`() =
        suspendTest {
            val t = team()
            val i = incident(incidents.nextNumber(), listOf(t), title = "Disk at 100% on db_1 C:\\data").also { incidents.save(it, null) }
            incidents.save(incident(incidents.nextNumber(), listOf(t), title = "Disk at 1000 on dbx1 C:data"), null)

            suspend fun found(query: String) = incidents.list(IncidentFilter(query = query), null, 50).items.map { it.id }
            listOf(i.key.lowercase(), "${i.key} DISK AT", " 100% ", "db_1", "c:\\DATA").forEach {
                assertEquals(listOf(i.id), found(it), "search for $it")
            }
            assertTrue(found("db%1").isEmpty(), "% is a character to find")
            assertEquals(2, found("  ").size, "a blank search finds all")
        }

    @Test
    fun `incident scan honours the time range`() =
        suspendTest {
            val t = team()
            incidents.save(incident(incidents.nextNumber(), listOf(t), at = now.minus(10, ChronoUnit.DAYS)), null)
            incidents.save(incident(incidents.nextNumber(), listOf(t), at = now.minus(1, ChronoUnit.DAYS)), null)
            val seen = mutableListOf<Incident>()
            reports.incidents(IncidentFilter(from = now.minus(2, ChronoUnit.DAYS), to = now)) { seen += it }
            assertEquals(1, seen.size)
        }

    @Test
    fun `history is kept per alert or incident, ordered by event time, with its actor and data`() =
        suspendTest {
            val i = savedIncident(team())
            val ana = user("Ana")
            val late =
                ActivityEntry(
                    Ids.new(),
                    Subject.incident(i.id),
                    now,
                    ActivityKind.NOTE,
                    Actor.User(ana, "Ana"),
                    "late",
                    mapOf("alertId" to "x"),
                )
            val early =
                ActivityEntry(
                    Ids.new(),
                    Subject.incident(i.id),
                    now.minusSeconds(60),
                    ActivityKind.NOTE,
                    Actor.Integration("grafana", "grafana"),
                    "early",
                )
            timeline.append(late)
            timeline.append(early)
            assertEquals(listOf(early, late), timeline.list(Subject.incident(i.id)))
            val a = alert("h", team())
            alerts.save(a, null)
            val ack =
                ActivityEntry(
                    Ids.new(),
                    Subject.alert(a.id),
                    now,
                    ActivityKind.ACKNOWLEDGED,
                    Actor.User(ana, "Ana"),
                    "Acknowledged.",
                )
            timeline.append(ack)
            assertEquals(listOf(ack), timeline.list(Subject.alert(a.id)))
            assertTrue(timeline.list(Subject.alert(i.id)).isEmpty(), "an incident id is not an alert")
            assertTrue(timeline.list(Subject.incident(Ids.new())).isEmpty())
        }

    // ---- alerts ----

    @Test
    fun `alerts by fingerprint return the latest`() =
        suspendTest {
            val t = team()
            val old = alert("fp", t, now.minusSeconds(3600)).copy(status = AlertStatus.RESOLVED)
            val new = alert("fp", t, now)
            alerts.save(old, null)
            alerts.save(new, null)
            assertEquals(new.id, alerts.latestByFingerprint(listOf(t), "fp")!!.id)
            assertNull(alerts.latestByFingerprint(listOf(t), "none"))
            alerts.save(old.copy(count = 2, version = 2), 1)
            assertEquals(new.id, alerts.latestByFingerprint(listOf(t), "fp")!!.id, "an update of an older alert keeps the latest")
        }

    /** Alertmanager retries and many replicas send one signal several times at once. */
    @Test
    fun `concurrent signals with one fingerprint make one alert and one incident`() =
        suspendTest {
            val team = asCaller(Principal.system) { organization.createTeam("Ops", "ops-${Ids.new().toString().take(6)}", null) }
            val signal = AlertSignal("Disk full", Severity.SEV1, teamIds = listOf(team.id), fingerprint = "race")
            val results =
                (1..8)
                    .map {
                        async(
                            Dispatchers.IO,
                        ) { runCatching { asCaller(Principal.system) { alertService.ingest(signal) } } }
                    }.awaitAll()
            results.forEach { it.getOrThrow() }
            assertEquals(1, results.count { it.getOrThrow().created })
            val alerts = alerts.list(AlertFilter(teamIds = setOf(team.id)), null, 50).items
            assertEquals(1, alerts.size)
            assertEquals(8L, alerts.single().count)
            val incident = incidents.list(IncidentFilter(teamIds = setOf(team.id)), null, 50).items.single()
            assertEquals(listOf(alerts.single().id), incident.alertIds)
        }

    @Test
    fun `a warning becomes critical, many replicas report it at once, and one incident opens`() =
        suspendTest {
            val team = asCaller(Principal.system) { organization.createTeam("Ops", "ops-${Ids.new().toString().take(6)}", null) }
            val warning = AlertSignal("Disk full", Severity.SEV3, teamIds = listOf(team.id), fingerprint = "raise")
            asCaller(Principal.system) { alertService.ingest(warning) }
            val results =
                (1..8)
                    .map {
                        async(Dispatchers.IO) {
                            runCatching { asCaller(Principal.system) { alertService.ingest(warning.copy(severity = Severity.SEV1)) } }
                        }
                    }.awaitAll()
                    .map { it.getOrThrow() }
            val alert = alerts.list(AlertFilter(teamIds = setOf(team.id)), null, 50).items.single()
            assertEquals(Severity.SEV1 to 9L, alert.severity to alert.count)
            val incident = incidents.list(IncidentFilter(teamIds = setOf(team.id)), null, 50).items.single()
            assertEquals(listOf(alert.id), incident.alertIds)
            assertEquals(listOf(incident.key), results.mapNotNull { it.incidentKey })
        }

    @Test
    fun `a severe alert has no incident yet, many replicas report it at once, and one incident opens`() =
        suspendTest {
            val team = asCaller(Principal.system) { organization.createTeam("Ops", "ops-${Ids.new().toString().take(6)}", null) }
            val severe = AlertSignal("Disk full", Severity.SEV1, teamIds = listOf(team.id), fingerprint = "late")
            val agentAlone = Principal(Actor.Agent(agent(), "A"), null, OrgRole.MEMBER, setOf(TokenScope.READ, TokenScope.WRITE), Ids.new())
            assertNull(asCaller(agentAlone) { alertService.ingest(severe) }.incidentKey)
            val results =
                (1..8)
                    .map { async(Dispatchers.IO) { asCaller(Principal.system) { alertService.ingest(severe) } } }
                    .awaitAll()
            val alert = alerts.list(AlertFilter(teamIds = setOf(team.id)), null, 50).items.single()
            assertEquals(9L, alert.count)
            val incident = incidents.list(IncidentFilter(teamIds = setOf(team.id)), null, 50).items.single()
            assertEquals(incident.id, alert.incidentId)
            assertEquals(listOf(alert.id), incident.alertIds)
            assertEquals(listOf(incident.key), results.mapNotNull { it.incidentKey })
        }

    @Test
    fun `an alert starts as major and becomes critical in the same moment, and one incident opens`() =
        suspendTest {
            val team = asCaller(Principal.system) { organization.createTeam("Ops", "ops-${Ids.new().toString().take(6)}", null) }
            val major = AlertSignal("Disk full", Severity.SEV2, teamIds = listOf(team.id))
            repeat(20) { n ->
                listOf(Severity.SEV2, Severity.SEV1, Severity.SEV2, Severity.SEV1)
                    .map {
                        async(Dispatchers.IO) {
                            asCaller(Principal.system) { alertService.ingest(major.copy(fingerprint = "$n", severity = it)) }
                        }
                    }.awaitAll()
            }
            assertEquals(20, incidents.list(IncidentFilter(teamIds = setOf(team.id)), null, 50).items.size)
        }

    @Test
    fun `an incident keeps its alert while the alert changes`() =

        suspendTest {
            val t = team("a")
            val inc = savedIncident(t)
            val first = alert("linked", t).copy(incidentId = inc.id)
            alerts.save(first, null)
            val writer =
                async(Dispatchers.IO) {
                    var a = first
                    repeat(500) { a = a.copy(count = a.count + 1, version = a.version + 1).also { next -> alerts.save(next, a.version) } }
                }
            val readers =
                (1..4).map {
                    async(Dispatchers.IO) {
                        buildList {
                            while (!writer.isCompleted) add(runCatching { incidents.get(inc.id)!!.alertIds })
                        }
                    }
                }
            writer.await()
            readers.awaitAll().flatten().forEach { assertEquals(listOf(first.id), it.getOrThrow()) }
        }

    @Test
    fun `an alert opens one incident, the lists show both at once, and a second incident for the alert is not kept`() =
        suspendTest {
            val t = team()
            val alert = alert("opens", t).also { alerts.save(it, null) }
            val byTeam = AlertFilter(teamIds = setOf(t))
            assertNull(
                alerts
                    .list(byTeam, null, 10)
                    .items
                    .single()
                    .incidentId,
            )
            assertEquals(emptyList(), incidents.list(IncidentFilter(teamIds = setOf(t)), null, 10).items)

            val first = incident(incidents.nextNumber(), listOf(t))
            incidents.saveOpenedBy(alert.id, first)
            val second = incident(incidents.nextNumber(), listOf(t))
            assertFailsWith<Conflict> { incidents.saveOpenedBy(alert.id, second) }

            assertNull(incidents.get(second.id))
            assertEquals(
                first.id,
                alerts
                    .list(byTeam, null, 10)
                    .items
                    .single()
                    .incidentId,
            )
            assertEquals(listOf(listOf(alert.id)), incidents.list(IncidentFilter(teamIds = setOf(t)), null, 10).items.map { it.alertIds })
            assertFailsWith<Conflict>("a writer that read the alert before the link reads it again") {
                alerts.save(alert.copy(count = 2, version = alert.version + 1), alert.version)
            }
        }

    @Test
    fun `a team has at most one open alert for a fingerprint`() =
        suspendTest {
            val a = team("a")
            val b = team("b")
            val open = alert("one", a)
            alerts.save(open, null)
            assertFailsWith<Conflict> { alerts.save(alert("one", a, now.plusSeconds(1)), null) }
            alerts.save(alert("one", b), null)
            alerts.save(alert("one", a, now.minusSeconds(60)).copy(status = AlertStatus.RESOLVED), null)
            alerts.save(open.copy(status = AlertStatus.RESOLVED, version = 2), 1)
            alerts.save(alert("one", a, now.plusSeconds(2)), null)
        }

    @Test
    fun `alert counts group by team and UTC day with the same filter as the list`() =
        suspendTest {
            val a = team("a")
            val b = team("b")
            val inc = savedIncident(a)
            val day = Instant.parse("2026-03-10T12:00:00Z")
            listOf(
                alert("s1", a, day),
                alert("s2", a, day.plusSeconds(3600)).copy(incidentId = inc.id),
                alert("s3", a, day.plusSeconds(13 * 3600)),
                alert("s4", b, day, sev = Severity.SEV1),
                alert("s5", a, day.minusSeconds(86_400 * 30)),
            ).forEach { alerts.save(it, null) }
            val counts = reports.alertCounts(AlertFilter(from = day.minusSeconds(86_400), to = day.plusSeconds(86_400)))
            assertEquals(
                setOf(
                    AlertCount(a, java.time.LocalDate.parse("2026-03-10"), 2, 1),
                    AlertCount(a, java.time.LocalDate.parse("2026-03-11"), 1, 0),
                    AlertCount(b, java.time.LocalDate.parse("2026-03-10"), 1, 0),
                ),
                counts.toSet(),
            )
            assertEquals(
                listOf(AlertCount(b, java.time.LocalDate.parse("2026-03-10"), 1, 0)),
                reports.alertCounts(AlertFilter(severities = setOf(Severity.SEV1), teamIds = setOf(b))),
            )
        }

    @Test
    fun `alerts by fingerprint are found per team`() =
        suspendTest {
            val ta = team("a")
            val tb = team("b")
            val a = alert("fp", ta)
            val b = alert("fp", tb, now.minusSeconds(60))
            alerts.save(a, null)
            alerts.save(b, null)
            assertEquals(a.id, alerts.latestByFingerprint(listOf(ta), "fp")!!.id)
            assertEquals(b.id, alerts.latestByFingerprint(listOf(tb), "fp")!!.id)
            assertNull(alerts.latestByFingerprint(listOf(team("c")), "fp"))
        }

    @Test
    fun `alerts list, filter, paginate and enforce versions`() =
        suspendTest {
            val ta = team("a")
            val tb = team("b")
            val items = (0 until 5).map { alert("fp$it", if (it < 2) ta else tb, now.minusSeconds(it * 10L)) }
            items.forEach { alerts.save(it, null) }
            val pg = alerts.list(AlertFilter(), null, 2)
            assertEquals(listOf(items[0].id, items[1].id), pg.items.map { it.id })
            val pg2 = alerts.list(AlertFilter(), pg.nextCursor, 2)
            assertEquals(listOf(items[2].id, items[3].id), pg2.items.map { it.id })
            assertEquals(2, alerts.list(AlertFilter(teamIds = setOf(ta)), null, 10).items.size)
            assertEquals(1, alerts.list(AlertFilter(query = "ALERT FP3"), null, 10).items.size)
            val acked = items[0].copy(status = AlertStatus.ACKNOWLEDGED, version = 2)
            alerts.save(acked, 1)
            assertFailsWith<Conflict> { alerts.save(acked.copy(version = 3), 1) }
            assertEquals(1, alerts.list(AlertFilter(statuses = setOf(AlertStatus.ACKNOWLEDGED)), null, 10).items.size)
        }

    @Test
    fun `a responder finds an alert by any literal part of its title, in any case`() =
        suspendTest {
            val t = team()
            val a = alert("a", t).copy(title = "Disk at 100% on db_1 C:\\data").also { alerts.save(it, null) }
            alerts.save(alert("b", t).copy(title = "Disk at 1000 on dbx1 C:data"), null)
            listOf("DISK AT 100%", "db_1", "c:\\DATA").forEach {
                assertEquals(listOf(a.id), alerts.list(AlertFilter(query = it), null, 50).items.map { f -> f.id }, "search for $it")
            }
            assertEquals(0, alerts.count(AlertFilter(query = "db%1")))
            assertEquals(2, alerts.count(AlertFilter(query = " ")))
        }

    @Test
    fun `alert pages go from the newest to the oldest alert, also inside one second`() =
        suspendTest {
            val t = team()
            val second = now.truncatedTo(ChronoUnit.SECONDS)
            val newestFirst =
                listOf(123_456_000L, 123_000_000L, 0L).map { nanos ->
                    alert("n$nanos", t, second.plusNanos(nanos)).also { alerts.save(it, null) }.id
                }
            val sameInstant = List(4) { alert("same$it", t, second.minusSeconds(1)).also { a -> alerts.save(a, null) }.id }
            val seen = mutableListOf<UUID>()
            var cursor: String? = null
            do {
                val page = alerts.list(AlertFilter(), cursor, 1)
                seen += page.items.map { it.id }
                cursor = page.nextCursor
            } while (cursor != null)
            assertEquals(newestFirst + sameInstant.sortedByDescending { "$it" }, seen)
        }

    @Test
    fun `an alert list refuses a cursor that it did not make`() =
        suspendTest {
            alerts.save(alert("one", team()), null)
            listOf("2", "yesterday|${Ids.new()}", "$now|2", "$now", "").forEach {
                assertFailsWith<Invalid>("cursor '$it'") { alerts.list(AlertFilter(), it, 10) }
            }
        }

    @Test
    fun `alerts count exactly with the filter, beyond one page`() =
        suspendTest {
            val ta = team("a")
            val tb = team("b")
            val firing = (0 until 130).map { alert("c$it", if (it % 2 == 0) ta else tb, now.minusSeconds(it.toLong())) }
            firing.forEach { alerts.save(it, null) }
            listOf(AlertStatus.ACKNOWLEDGED, AlertStatus.RESOLVED).forEach { s -> alerts.save(alert("x$s", ta).copy(status = s), null) }
            assertEquals(130, alerts.count(AlertFilter(statuses = setOf(AlertStatus.FIRING))))
            assertEquals(65, alerts.count(AlertFilter(statuses = setOf(AlertStatus.FIRING), teamIds = setOf(ta))))
            assertEquals(131, alerts.count(AlertFilter(statuses = setOf(AlertStatus.FIRING, AlertStatus.ACKNOWLEDGED))))
            assertEquals(132, alerts.count(AlertFilter()))
            assertEquals(0, alerts.count(AlertFilter(teamIds = setOf(Ids.new()))))
        }

    // ---- identity ----

    @Test
    fun `users are unique by email and found by external id`() =
        suspendTest {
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
    fun `a refused email change leaves both users with their own email`() =
        suspendTest {
            val a = User(Ids.new(), "a@example.com", "A", createdAt = now)
            val b = User(Ids.new(), "b@example.com", "B", createdAt = now)
            listOf(a, b).forEach { users.save(it) }
            assertFailsWith<Conflict> { users.save(b.copy(email = a.email)) }
            assertEquals(a, users.byEmail("a@example.com"))
            assertEquals(b, users.byEmail("b@example.com"))
            users.save(b.copy(email = "c@example.com"))
            assertNull(users.byEmail("b@example.com"))
        }

    @Test
    fun `two users cannot have the same sign-in subject or the same SCIM external id`() =
        suspendTest {
            val a = User(Ids.new(), "a@example.com", "A", externalId = "idp|a", scimExternalId = "ext-a", createdAt = now)
            val b = User(Ids.new(), "b@example.com", "B", createdAt = now)
            listOf(a, b).forEach { users.save(it) }
            assertFailsWith<Conflict> { users.save(b.copy(externalId = "idp|a")) }
            assertFailsWith<Conflict> { users.save(b.copy(scimExternalId = "ext-a")) }
            assertEquals(b, users.get(b.id))
            assertEquals(a, users.byExternalId("idp|a"))
            users.save(a.copy(externalId = "idp|a2", scimExternalId = "ext-a2"))
            assertNull(users.byExternalId("idp|a"))
            val moved = b.copy(externalId = "idp|a", scimExternalId = "ext-a")
            users.save(moved)
            assertEquals(moved, users.byExternalId("idp|a"))
            assertEquals(moved, users.byScimExternalId("ext-a"))
        }

    @Test
    fun `users with the agent admin opt-in are found`() =
        suspendTest {
            val on = User(Ids.new(), "on@example.com", "On", createdAt = now, allowAgentAdmin = true)
            users.save(on)
            users.save(User(Ids.new(), "off@example.com", "Off", createdAt = now))
            assertEquals(listOf(on), users.withAgentAdmin())
            users.save(on.copy(allowAgentAdmin = false))
            assertTrue(users.withAgentAdmin().isEmpty())
        }

    @Test
    fun `users list pages by email`() =
        suspendTest {
            listOf("c", "a", "d", "b").forEach { users.save(User(Ids.new(), "$it@example.com", it.uppercase(), createdAt = now)) }
            val pg = users.list(null, null, 3)
            assertEquals(listOf("a@example.com", "b@example.com", "c@example.com"), pg.items.map { it.email })
            assertEquals(listOf("d@example.com"), users.list(null, pg.nextCursor, 3).items.map { it.email })
            assertEquals(1, users.list("B", null, 10).items.size)
        }

    @Test
    fun `an administrator finds a person by any literal part of the name or email, in any case`() =
        suspendTest {
            val ana = User(Ids.new(), "ana_b@example.com", "Ana 100% \\ops", createdAt = now).also { users.save(it) }
            users.save(User(Ids.new(), "anaxb@example.com", "Ana 1000 ops", createdAt = now))
            listOf("ANA_B", "100%", "\\OPS").forEach {
                assertEquals(listOf(ana), users.list(it, null, 10).items, "search for $it")
            }
            assertTrue(users.list("ana%b", null, 10).items.isEmpty(), "% is a character to find")
        }

    @Test
    fun `users by ids returns the known users in any page`() =
        suspendTest {
            val saved =
                listOf("e", "f", "g").map {
                    User(Ids.new(), "$it@example.com", it.uppercase(), createdAt = now).also { u ->
                        users.save(u)
                    }
                }
            val found = users.byIds(listOf(saved[2].id, saved[0].id, Ids.new()))
            assertEquals(setOf(saved[0].id, saved[2].id), found.map { it.id }.toSet())
            assertTrue(users.byIds(emptyList()).isEmpty())
        }

    @Test
    fun `users are found by team, by group and by SCIM external id`() =
        suspendTest {
            val t1 = team("t1")
            val t2 = team("t2")
            val a = User(Ids.new(), "a@example.com", "A", teams = mapOf(t1 to TeamRole.ADMIN), idpGroups = setOf("g1"), createdAt = now)
            val b =
                User(
                    Ids.new(),
                    "b@example.com",
                    "B",
                    teams = mapOf(t2 to TeamRole.MEMBER),
                    scimGroups = setOf("g2"),
                    scimExternalId = "ext-b",
                    createdAt = now,
                )
            val c = User(Ids.new(), "c@example.com", "C", createdAt = now)
            listOf(a, b, c).forEach { users.save(it) }
            assertEquals(listOf(a), users.byTeam(t1))
            assertEquals(setOf(a.id, b.id), users.withGroups(setOf("g1", "g2", "g3")).map { it.id }.toSet())
            assertEquals(listOf(b), users.withGroups(setOf("g2")))
            assertTrue(users.withGroups(emptySet()).isEmpty())
            assertEquals(b, users.byScimExternalId("ext-b"))
            assertNull(users.byScimExternalId("missing"))
            users.save(a.copy(teams = emptyMap(), idpGroups = emptySet()))
            assertTrue(users.byTeam(t1).isEmpty())
            assertTrue(users.withGroups(setOf("g1")).isEmpty())
        }

    @Test
    fun `teams are found by alert label`() =
        suspendTest {
            val t = Team(Ids.new(), "sre", "SRE", createdAt = now)
            teams.save(t)
            assertEquals(t, teams.byAlertLabel("sre"))
            teams.delete(t.id)
            assertNull(teams.get(t.id))
        }

    @Test
    fun `teams keep their group links and directory groups round trip`() =
        suspendTest {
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

    // ---- agents ----

    @Test
    fun `agents are found by their identity provider client`() =
        suspendTest {
            val t = team()
            val a =
                Agent(
                    Ids.new(),
                    "Bot",
                    kind = AgentKind.EXTERNAL,
                    actions = setOf(AgentAction.ANALYZE),
                    clientId = "bot-client",
                    triggers = listOf(AgentTrigger(teamIds = listOf(t))),
                    createdAt = now,
                    updatedAt = now,
                )
            agentStore.save(a)
            assertEquals(a, agentStore.byClientId("bot-client"))
            assertNull(agentStore.byClientId("other"))
            agentStore.delete(a.id)
            assertNull(agentStore.byClientId("bot-client"))
        }

    @Test
    fun `runs are found by their delegation`() =
        suspendTest {
            val r = run(agent(), savedIncident(team()), now).copy(delegationId = "jti-1", delegatedTokenSealed = "sealed")
            runs.save(r, null)
            assertEquals(r, runs.byDelegation("jti-1"))
            assertNull(runs.byDelegation("jti-2"))
        }

    @Test
    fun `claiming runs is atomic and oldest first`() =
        suspendTest {
            val a1 = agent()
            val a2 = agent()
            val subject = savedIncident(team())
            val r1 = run(a1, subject, now.minusSeconds(30))
            val r2 = run(a1, subject, now.minusSeconds(20))
            val other = run(a2, subject, now)
            listOf(r1, r2, other).forEach { runs.save(it, null) }
            val claimed = runs.claim(a1, 1, now)
            assertEquals(listOf(r1.id), claimed.map { it.id })
            assertEquals(RunStatus.DISPATCHED, runs.get(r1.id)!!.status)
            assertEquals(listOf(r2.id), runs.claim(a1, 5, now).map { it.id })
            assertTrue(runs.claim(a1, 5, now).isEmpty())
            assertEquals(3, runs.active().size)
            assertEquals(3, runs.bySubject(subject.id).size)
        }

    @Test
    fun `runs that wait for approval or are finished are not active`() =
        suspendTest {
            val a = agent()
            val subject = savedIncident(team())
            val working = run(a, subject, now)
            val waiting = run(a, subject, now).copy(status = RunStatus.AWAITING_APPROVAL, requiresApproval = true)
            val done = run(a, subject, now).copy(status = RunStatus.REJECTED)
            listOf(working, waiting, done).forEach { runs.save(it, null) }
            assertEquals(listOf(working.id), runs.active().map { it.id })
            assertEquals(RunStatus.AWAITING_APPROVAL, runs.get(waiting.id)!!.status)
            assertTrue(runs.get(waiting.id)!!.requiresApproval)
        }

    @Test
    fun `an active run keeps the time of its last report and a run with no report has none`() =
        suspendTest {
            val a = agent()
            val subject = savedIncident(team())
            val silent = run(a, subject, now).copy(status = RunStatus.RUNNING, startedAt = now)
            val reporting = silent.copy(id = Ids.new(), lastReportAt = now.plusSeconds(60))
            listOf(silent, reporting).forEach { runs.save(it, null) }
            assertEquals(
                mapOf(silent.id to null, reporting.id to now.plusSeconds(60)),
                runs.active().associate { it.id to it.lastReportAt },
            )
        }

    @Test
    fun `concurrent claims never hand out a run twice`() =
        suspendTest {
            val a = agent()
            val subject = savedIncident(team())
            repeat(40) { runs.save(run(a, subject, now.minusSeconds(it.toLong())), null) }
            val got = java.util.concurrent.ConcurrentLinkedQueue<UUID>()
            (0 until 8).map { launch(Dispatchers.IO) { repeat(10) { runs.claim(a, 3, now).forEach { got += it.id } } } }.joinAll()
            assertEquals(40, got.size)
            assertEquals(40, got.toSet().size)
        }

    @Test
    fun `llm config round trip`() =
        suspendTest {
            assertNull(config.llm())
            val c = LlmConfig(model = "m", enabled = true, tokenParams = mapOf("audience" to "api"), headers = mapOf("X-Org" to "acme"))
            config.saveLlm(c)
            assertEquals(c, config.llm())
        }

    // ---- policy ----

    @Test
    fun `settings upsert by scope and key`() =
        suspendTest {
            val v = SettingValue(Scope.TEAM, team(), "k", "1", updatedBy = Actor.system, updatedAt = now)
            settings.save(v)
            settings.save(v.copy(value = "2"))
            val org = SettingValue(Scope.ORG, null, "k", "3", updatedBy = Actor.system, updatedAt = now)
            settings.save(org)
            assertEquals(setOf("2", "3"), settings.all().map { it.value }.toSet())
            settings.delete(v)
            settings.delete(org)
            assertTrue(settings.all().isEmpty())
        }

    // ---- on-call ----

    private fun schedule(
        team: UUID,
        people: List<UUID>,
    ) = Schedule(
        Ids.new(),
        listOf(team),
        "Primary",
        "Europe/Berlin",
        listOf(ScheduleRotation(startsAt = now, participants = people)),
        createdAt = now,
        updatedAt = now,
    )

    @Test
    fun `schedules round trip by team and enforce optimistic concurrency`() =
        suspendTest {
            val t1 = team("t1")
            val t2 = team("t2")
            val people = listOf(user("U1"), user("U2"))
            val s = schedule(t1, people)
            schedules.save(s, null)
            schedules.save(schedule(t2, people), null)
            assertEquals(s, schedules.get(s.id))
            assertEquals(listOf(s), schedules.byTeam(t1))
            assertEquals(2, schedules.list().size)
            assertFailsWith<Conflict> { schedules.save(s, null) }
            val v2 = s.copy(name = "Secondary", version = 2)
            schedules.save(v2, 1)
            assertFailsWith<Conflict> { schedules.save(s.copy(name = "stale", version = 2), 1) }
            assertEquals("Secondary", schedules.get(s.id)!!.name)
            val nights =
                ScheduleRotation(
                    "Nights",
                    now,
                    12,
                    PeriodUnit.HOURS,
                    people.reversed(),
                    listOf(DailyWindow(LocalTime.of(20, 0), LocalTime.of(8, 0)), DailyWindow(LocalTime.of(12, 30), LocalTime.of(13, 15))),
                )
            val v3 = v2.copy(rotations = v2.rotations + nights, version = 3)
            schedules.save(v3, 2)
            assertEquals(v3, schedules.get(s.id))
            val v4 = v3.copy(rotations = listOf(nights), version = 4)
            schedules.save(v4, 3)
            assertEquals(v4, schedules.get(s.id))
            schedules.delete(s.id)
            assertNull(schedules.get(s.id))
        }

    private fun cover(
        s: Schedule,
        person: UUID,
    ) = ScheduleOverride(
        Ids.new(),
        s.id,
        person,
        now,
        now.plusSeconds(3600),
        createdBy = person,
        createdAt = now,
    )

    @Test
    fun `overrides are found by overlap in creation order and by person`() =
        suspendTest {
            val t1 = team("t1")
            val u1 = user("U1")
            val u2 = user("U2")
            val u9 = user("U9")
            val s1 = schedule(t1, listOf(u1)).also { schedules.save(it, null) }.id
            val s2 = schedule(t1, listOf(u1)).also { schedules.save(it, null) }.id

            fun o(
                start: Long,
                end: Long,
                created: Long,
                user: UUID = u1,
                schedule: UUID = s1,
            ) = ScheduleOverride(
                Ids.new(),
                schedule,
                user,
                now.plus(start, ChronoUnit.HOURS),
                now.plus(end, ChronoUnit.HOURS),
                "sick",
                u9,
                now.plusSeconds(created),
            )
            val late = o(0, 10, 2)
            val early = o(5, 8, 1)
            val outside = o(20, 30, 0)
            val other = o(0, 10, 0, schedule = s2)
            val bob = o(0, 3, 3, user = u2)
            listOf(late, early, outside, other, bob).forEach { overrides.save(it) }
            assertEquals(listOf(early, late, bob), overrides.overlapping(s1, now.plus(1, ChronoUnit.HOURS), now.plus(9, ChronoUnit.HOURS)))
            assertEquals(listOf(early, late), overrides.overlapping(s1, now.plus(5, ChronoUnit.HOURS), now.plus(6, ChronoUnit.HOURS)))
            assertTrue(
                overrides.overlapping(s1, now.plus(10, ChronoUnit.HOURS), now.plus(20, ChronoUnit.HOURS)).isEmpty(),
                "end and start are exclusive",
            )
            assertEquals(setOf(outside.id), overrides.endingAfter(t1, u1, now.plus(12, ChronoUnit.HOURS)).map { it.id }.toSet())
            overrides.save(late.copy(endsAt = now.plus(1, ChronoUnit.HOURS)))
            assertEquals(now.plus(1, ChronoUnit.HOURS), overrides.get(late.id)!!.endsAt)
            overrides.delete(early.id)
            assertNull(overrides.get(early.id))
            schedules.delete(s1)
            assertNull(overrides.get(late.id), "the overrides of a schedule go with it")
            assertNotNull(overrides.get(other.id))
        }

    // ---- escalation ----

    private suspend fun policy(
        team: UUID,
        schedule: UUID,
        user: UUID,
    ) = EscalationPolicy(
        Ids.new(),
        team,
        "Default",
        "d",
        listOf(EscalationLevel(5, listOf(EscalationTarget(TargetKind.SCHEDULE, schedule), EscalationTarget(TargetKind.USER, user)))),
        1,
        true,
        now,
        now,
    )

    private suspend fun savedPolicy(team: UUID): EscalationPolicy {
        val u = user("U1")
        val s = schedule(team, listOf(u)).also { schedules.save(it, null) }
        return policy(team, s.id, u).also { escalationPolicies.save(it, null) }
    }

    @Test
    fun `escalation policies round trip by team and enforce optimistic concurrency`() =
        suspendTest {
            val t1 = team("t1")
            val a = savedPolicy(t1)
            savedPolicy(team("t2"))
            assertEquals(a, escalationPolicies.get(a.id))
            assertEquals(listOf(a), escalationPolicies.byTeam(t1))
            assertFailsWith<Conflict> { escalationPolicies.save(a, null) }
            escalationPolicies.save(a.copy(name = "Night", version = 2), 1)
            assertFailsWith<Conflict> { escalationPolicies.save(a.copy(name = "stale", version = 2), 1) }
            assertEquals("Night", escalationPolicies.get(a.id)!!.name)
            escalationPolicies.delete(a.id)
            assertNull(escalationPolicies.get(a.id))
        }

    @Test
    fun `due escalations are claimed earliest first and wait for their lease`() =
        suspendTest {
            val t1 = team("t1")
            val u1 = user("U1")
            val p1 = savedPolicy(t1).id
            val p2 = savedPolicy(t1).id

            suspend fun e(
                minutes: Long,
                status: EscalationStatus = EscalationStatus.ACTIVE,
                policy: UUID = p1,
            ): Escalation {
                val alert = alert("e-${Ids.new()}", t1).also { alerts.save(it, null) }
                return Escalation(
                    alert.id,
                    t1,
                    policy,
                    status,
                    0,
                    0,
                    now.plus(minutes, ChronoUnit.MINUTES),
                    listOf(EscalationPage(now, 1, 0, listOf(u1))),
                    now,
                    now,
                )
            }
            val late = e(-1)
            val early = e(-5)
            val future = e(10)
            val stopped = e(-9, EscalationStatus.ACKNOWLEDGED)
            val other = e(-2, policy = p2)
            listOf(late, early, future, stopped, other).forEach { escalations.save(it, null) }
            assertEquals(early, escalations.get(early.id))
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
            val acked =
                early2.copy(
                    status = EscalationStatus.ACKNOWLEDGED,
                    nextAt = null,
                    version = early2.version + 1,
                    pages = early2.pages + EscalationPage(now.plusSeconds(5), 1, 0, listOf(u1), manual = true),
                )
            escalations.save(acked, early2.version)
            assertFailsWith<Conflict> { escalations.save(early2.copy(version = early2.version + 1), early2.version) }
            assertEquals(acked, escalations.get(early.id))
            assertEquals(
                setOf(other.id, late.id),
                escalations
                    .claimDue(now.plus(lease).plus(lease), 10, lease)
                    .map {
                        it.id
                    }.toSet(),
                "a stopped escalation is not claimed",
            )
        }

    @Test
    fun `the search for lost pages finds the alerts that started to fire in its time and have no escalation since then`() =
        suspendTest {
            val (t1, t2) = team("t1") to team("t2")
            val p1 = savedPolicy(t1).id
            val from = now.minusSeconds(3600)

            suspend fun firing(
                name: String,
                since: Instant?,
                startedAt: Instant? = null,
            ): Alert {
                val a = alert(name, t1).copy(teamIds = listOf(t2, t1), severity = Severity.SEV2, firingSince = since)
                alerts.save(a, null)
                assertEquals(a, alerts.get(a.id))
                if (startedAt != null) {
                    escalations.save(
                        Escalation(a.id, t1, p1, EscalationStatus.RESOLVED, startedAt = startedAt, updatedAt = startedAt),
                        null,
                    )
                }
                return a
            }
            val last = firing("last", now)
            val first = firing("first", from)
            val again = firing("fires again", now.minusSeconds(10), startedAt = now.minusSeconds(11))
            firing("too old", from.minusMillis(1))
            firing("too new", now.plusMillis(1))
            firing("saved before Mayday kept the time", null)
            firing("paged", now.minusSeconds(10), startedAt = now.minusSeconds(10))
            assertEquals(
                listOf(first, again, last).map { UnpagedAlert(it.id, Severity.SEV2, listOf(t2, t1), it.firingSince!!) },
                escalations.unpaged(from, now),
            )
        }

    @Test
    fun `concurrent claims never hand out a due escalation twice`() =
        suspendTest {
            val t1 = team("t1")
            val p1 = savedPolicy(t1).id
            val all =
                (1..40).map {
                    val alert = alert("c$it", t1).also { a -> alerts.save(a, null) }
                    Escalation(alert.id, t1, p1, EscalationStatus.ACTIVE, 0, 0, now.minusSeconds(it.toLong()), emptyList(), now, now)
                }
            all.forEach { escalations.save(it, null) }
            val claimed =
                (1..6)
                    .map {
                        async(Dispatchers.IO) { escalations.claimDue(now, 10, java.time.Duration.ofSeconds(30)).map { it.id } }
                    }.awaitAll()
                    .flatten()
            assertEquals(claimed.size, claimed.toSet().size, "no escalation is claimed twice")
            assertEquals(all.map { it.id }.toSet(), claimed.toSet())
        }

    @Test
    fun `a page that the pager cannot deliver stays marked as failed`() =
        suspendTest {
            clock.at = Instant.parse("2026-03-10T12:00:00.123456789Z")
            val t = asCaller(Principal.system) { organization.createTeam("Ops", "ops", null) }
            savedPolicy(t.id)
            pager.fail = true
            val signal = AlertSignal("Disk full", Severity.SEV1, teamIds = listOf(t.id))
            val alert = asCaller(Principal.system) { alertService.ingest(signal) }.alert
            assertEquals(listOf(true), asCaller(Principal.system) { escalationQueries.escalation(alert.id) }.pages.map { it.failed })
        }

    @Test
    fun `an escalation keeps every page, and an earlier page can still turn out to be undelivered`() =
        suspendTest {
            val t = team()
            val u = user("U1")
            val alert = alert("pages", t).also { alerts.save(it, null) }
            val all = (1..102L).map { EscalationPage(now.plusSeconds(it), 1, 0, listOf(u), manual = it % 2 == 0L) }
            var saved = Escalation(alert.id, t, savedPolicy(t).id, EscalationStatus.ACTIVE, 0, 0, now, all.take(100), now, now)
            escalations.save(saved, null)

            suspend fun save(pages: List<EscalationPage>) {
                val next = saved.copy(pages = pages, version = saved.version + 1)
                escalations.save(next, saved.version)
                saved = next
                assertEquals(next, escalations.get(alert.id))
            }
            save(all.take(101))
            val failed = all.map { if (it == all[0] || it == all[100]) it.copy(failed = true) else it }
            save(failed.take(101))
            save(failed)
        }

    // ---- runbooks ----

    private fun runbook(
        team: UUID,
        title: String = "Disk full",
    ) = Runbook(
        Ids.new(),
        listOf(team),
        title,
        "1. Delete old logs.",
        AlertMatch("prometheus", mapOf("service" to "db"), "disk-*"),
        listOf("resolve_alert"),
        createdBy = Actor.system,
        createdAt = now,
        updatedAt = now,
    )

    @Test
    fun `runbooks round trip by team with their match and approval and enforce optimistic concurrency`() =
        suspendTest {
            val t1 = team("t1")
            val ana = user("Ana")
            val a = runbook(t1)
            runbooks.save(a, null)
            runbooks.save(runbook(team("t2")), null)
            assertEquals(a, runbooks.get(a.id))
            assertEquals(listOf(a), runbooks.byTeam(t1))
            assertFailsWith<Conflict> { runbooks.save(a, null) }
            val approved =
                a.copy(
                    status = RunbookStatus.APPROVED,
                    approvedBy = Actor.User(ana, "Ana"),
                    approvedAt = now,
                    version = 2,
                )
            runbooks.save(approved, 1)
            assertFailsWith<Conflict> { runbooks.save(a.copy(title = "stale", version = 2), 1) }
            assertEquals(approved, runbooks.get(a.id))
            runbooks.delete(a.id)
            assertNull(runbooks.get(a.id))
        }

    @Test
    fun `alert definitions, runbook approvals and runbook links round trip`() =
        suspendTest {
            val t1 = team("t1")
            val t2 = team("t2")
            val ana = user("Ana")
            val d = AlertDefinition(Ids.new(), "Disk", listOf(t2, t1), "loki", mapOf("job" to "disk"), listOf("host", "disk"), now, now)
            alertDefinitions.save(d, null)
            assertEquals(d, alertDefinitions.get(d.id))
            assertFailsWith<Conflict> { alertDefinitions.save(d, null) }
            val changed = d.copy(labels = emptyMap(), groupBy = listOf("host"), version = 2)
            alertDefinitions.save(changed, 1)
            assertFailsWith<Conflict> { alertDefinitions.save(changed.copy(version = 3), 1) }
            assertEquals(listOf(changed), alertDefinitions.list())
            alertDefinitions.delete(d.id)
            assertNull(alertDefinitions.get(d.id))
            val rb =
                runbook(
                    t1,
                ).copy(teamIds = listOf(t1, t2), proposedByTeam = t2, amendedByTeam = t1, proposerApproval = RunbookApproval(ana, now))
            runbooks.save(rb, null)
            assertEquals(rb, runbooks.get(rb.id))
            val a = alert("fp-rb", t1).copy(runbookUrl = "https://wiki.example.com/rb")
            alerts.save(a, null)
            assertEquals("https://wiki.example.com/rb", alerts.get(a.id)!!.runbookUrl)
        }

    @Test
    fun `alerts, runbooks and schedules keep their teams in order and each team finds them`() =
        suspendTest {
            val t1 = team("t1")
            val t2 = team("t2")
            val t3 = team("t3")
            val a = alert("fp", t2).copy(teamIds = listOf(t2, t1))
            alerts.save(a, null)
            assertEquals(listOf(t2, t1), alerts.get(a.id)!!.teamIds)
            assertEquals(a.id, alerts.latestByFingerprint(listOf(t1, t2), "fp")!!.id, "the order of the teams is not part of the scope")
            assertNull(alerts.latestByFingerprint(listOf(t1), "fp"), "one of the teams is another scope")
            assertEquals(listOf(a.id), alerts.list(AlertFilter(teamIds = setOf(t1)), null, 10).items.map { it.id })
            assertTrue(alerts.list(AlertFilter(teamIds = setOf(t3)), null, 10).items.isEmpty())
            val b = runbook(t1).copy(teamIds = listOf(t1, t3))
            runbooks.save(b, null)
            assertEquals(listOf(t1, t3), runbooks.get(b.id)!!.teamIds)
            assertEquals(listOf(b.id), runbooks.byTeam(t3).map { it.id })
            val s = schedule(t3, emptyList()).copy(teamIds = listOf(t3, t2))
            schedules.save(s, null)
            assertEquals(listOf(s), schedules.byTeam(t2))
            val o =
                ScheduleOverride(
                    Ids.new(),
                    s.id,
                    user("U1"),
                    now,
                    now.plusSeconds(3600),
                    createdBy = user("U2"),
                    createdAt = now,
                )
            overrides.save(o)
            assertEquals(listOf(o.id), overrides.endingAfter(t2, o.userId, now).map { it.id })
            schedules.save(s.copy(teamIds = listOf(t1), version = 2), 1)
            assertEquals(listOf(o.id), overrides.endingAfter(t1, o.userId, now).map { it.id }, "an override follows its schedule")
            assertTrue(overrides.endingAfter(t2, o.userId, now).isEmpty())
        }

    @Test
    fun `alerts and runs keep who resolved and the runbook`() =
        suspendTest {
            val t1 = team("t1")
            agent("Mayday agent", INTERNAL_AGENT_ID)
            val rb = runbook(t1).also { runbooks.save(it, null) }
            val agent = Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent")
            val alert =
                Alert(
                    Ids.new(),
                    "fp-${Ids.new()}",
                    "prometheus",
                    "Disk",
                    severity = Severity.SEV2,
                    status = AlertStatus.RESOLVED,
                    teamIds = listOf(t1),
                    firstSeenAt = now,
                    lastSeenAt = now,
                    resolvedAt = now,
                    resolvedBy = agent,
                    resolvedUnderRunbook = rb.id,
                )
            alerts.save(alert, null)
            assertEquals(alert, alerts.get(alert.id))
            val run =
                AgentRun(
                    Ids.new(),
                    INTERNAL_AGENT_ID,
                    "Mayday agent",
                    AgentAction.ANALYZE,
                    SubjectKind.ALERT,
                    alert.id,
                    "Disk",
                    trigger = RunTrigger.AUTO,
                    requestedBy = Actor.system,
                    createdAt = now,
                    alertId = alert.id,
                    runbookId = rb.id,
                    runbookTitle = "Disk full",
                    raisedAt = now,
                )
            runs.save(run, null)
            assertEquals(run, runs.get(run.id))
        }

    // ---- history ----

    @Test
    fun `history keeps the team, agent, runbook and policy that it refers to`() =
        suspendTest {
            val t = team()
            val a = agent()
            val rb = runbook(t).also { runbooks.save(it, null) }
            val p = savedPolicy(t)
            val alert = alert("h", t).also { alerts.save(it, null) }
            runs.save(run(a, savedIncident(t), now).copy(runbookId = rb.id), null)
            escalations.save(Escalation(alert.id, t, p.id, EscalationStatus.ACTIVE, 0, 0, now, emptyList(), now, now), null)
            assertFailsWith<Conflict> { teams.delete(t) }
            assertFailsWith<Conflict> { agentStore.delete(a) }
            assertFailsWith<Conflict> { runbooks.delete(rb.id) }
            assertFailsWith<Conflict> { escalationPolicies.delete(p.id) }
            assertNotNull(teams.get(t))
            assertNotNull(agentStore.get(a))
            assertNotNull(runbooks.get(rb.id))
            assertNotNull(escalationPolicies.get(p.id))
        }

    @Test
    fun `a schedule that an escalation policy pages stays, with its overrides`() =
        suspendTest {
            val t = team()
            val u = user("U1")
            val s = schedule(t, listOf(u)).also { schedules.save(it, null) }
            escalationPolicies.save(policy(t, s.id, u), null)
            val o = cover(s, u).also { overrides.save(it) }
            assertFailsWith<Conflict> { schedules.delete(s.id) }
            assertEquals(s, schedules.get(s.id))
            assertEquals(o, overrides.get(o.id))
        }

    @Test
    fun `a team that limits an agent trigger stays, so the trigger never widens to all teams`() =
        suspendTest {
            val t = team()
            val bot =
                Agent(
                    Ids.new(),
                    "Bot",
                    kind = AgentKind.INTERNAL,
                    actions = setOf(AgentAction.ANALYZE),
                    triggers = listOf(AgentTrigger(teamIds = listOf(t))),
                    createdAt = now,
                    updatedAt = now,
                )
            agentStore.save(bot)
            assertFailsWith<Conflict> { teams.delete(t) }
            assertEquals(bot, agentStore.get(bot.id))
            agentStore.save(bot.copy(triggers = emptyList()))
            teams.delete(t)
            assertNull(teams.get(t))
        }

    @Test
    fun `a team that proposed or last amended a runbook of another team stays`() =
        suspendTest {
            val proposer = team("proposer")
            val amender = team("amender")
            runbooks.save(runbook(team()).copy(proposedByTeam = proposer), null)
            runbooks.save(runbook(team()).copy(amendedByTeam = amender), null)
            assertFailsWith<Conflict> { teams.delete(proposer) }
            assertFailsWith<Conflict> { teams.delete(amender) }
        }

    @Test
    fun `an agent that changed a setting or a postmortem stays`() =
        suspendTest {
            val tuner = agent("Tuner")
            val writer = agent("Writer")
            settings.save(SettingValue(Scope.ORG, null, "k", "1", updatedBy = Actor.Agent(tuner, "Tuner"), updatedAt = now))
            val postmortem = Postmortem(summary = "s", updatedBy = Actor.Agent(writer, "Writer"), updatedAt = now)
            incidents.save(incident(incidents.nextNumber(), listOf(team())).copy(postmortem = postmortem), null)
            assertFailsWith<Conflict> { agentStore.delete(tuner) }
            assertFailsWith<Conflict> { agentStore.delete(writer) }
        }

    @Test
    fun `a person who writes many notes at the same time is the author of each one`() =
        suspendTest {
            val ana = Actor.User(user("Ana"), "Ana")
            val alert = alert("busy", team()).also { alerts.save(it, null) }
            List(16) {
                async(Dispatchers.Default) {
                    timeline.append(ActivityEntry(Ids.new(), Subject.alert(alert.id), now, ActivityKind.NOTE, ana, "Note $it"))
                }
            }.awaitAll()
            assertEquals(List(16) { ana }, timeline.list(Subject.alert(alert.id)).map { it.actor })
        }

    @Test
    fun `an agent whose setting a person changed again can be deleted`() =
        suspendTest {
            val tuner = agent("Tuner")
            val setting = SettingValue(Scope.ORG, null, "k", "1", updatedBy = Actor.Agent(tuner, "Tuner"), updatedAt = now)
            settings.save(setting)
            settings.save(setting.copy(value = "2", updatedBy = Actor.User(user("Ana"), "Ana")))
            agentStore.delete(tuner)
            assertNull(agentStore.get(tuner))
        }

    @Test
    fun `the settings, memberships and admins of a deleted team or project go with it`() =
        suspendTest {
            val t = team()
            val kept = team()
            val p = Project(Ids.new(), "Payments", createdAt = now).also { projects.save(it) }.id
            val u =
                User(
                    Ids.new(),
                    "ana@example.com",
                    "Ana",
                    teams = mapOf(t to TeamRole.ADMIN, kept to TeamRole.MEMBER),
                    projectAdmin = setOf(p),
                    createdAt = now,
                ).also { users.save(it) }
            val a =
                agentStore.get(agent())!!.copy(teams = mapOf(t to TeamRole.MEMBER, kept to TeamRole.MEMBER)).also { agentStore.save(it) }
            val org = SettingValue(Scope.ORG, null, "k", "1", updatedBy = Actor.system, updatedAt = now)
            listOf(org, org.copy(scope = Scope.TEAM, scopeId = t), org.copy(scope = Scope.PROJECT, scopeId = p)).forEach {
                settings.save(it)
            }
            teams.delete(t)
            projects.delete(p)
            assertEquals(listOf(org), settings.all())
            assertEquals(u.copy(teams = mapOf(kept to TeamRole.MEMBER), projectAdmin = emptySet()), users.byEmail(u.email))
            assertEquals(a.copy(teams = mapOf(kept to TeamRole.MEMBER)), agentStore.get(a.id))
        }

    /** Starts [delete] and the [changes] at the same moment on two threads. */
    private suspend fun race(
        changes: List<suspend () -> Unit>,
        delete: suspend () -> Unit,
    ) = coroutineScope {
        val ready = AtomicInteger()
        for (side in listOf(changes, listOf(delete))) {
            launch(Dispatchers.Default) {
                ready.incrementAndGet()
                while (ready.get() < 2) Thread.onSpinWait()
                side.forEach { it() }
            }
        }
    }

    @Test
    fun `an administrator disables people while another one deletes their team, and the people stay disabled`() =
        suspendTest {
            repeat(3) { round ->
                val t = team()
                val people =
                    List(80) { User(Ids.new(), "ana$round-$it@example.com", "Ana", teams = mapOf(t to TeamRole.MEMBER), createdAt = now) }
                coroutineScope { people.forEach { launch(Dispatchers.Default) { users.save(it) } } }
                race(people.map { u -> { users.save(u.copy(disabled = true, teams = emptyMap())) } }) { teams.delete(t) }
                assertEquals(emptyList(), users.byIds(people.map { it.id }).filter { !it.disabled || it.teams.isNotEmpty() })
            }
        }

    @Test
    fun `an administrator disables people while another one deletes the project they manage, and the people stay disabled`() =
        suspendTest {
            repeat(3) { round ->
                val p = Project(Ids.new(), "Payments", createdAt = now).also { projects.save(it) }.id
                val people = List(80) { User(Ids.new(), "ana$round-$it@example.com", "Ana", projectAdmin = setOf(p), createdAt = now) }
                coroutineScope { people.forEach { launch(Dispatchers.Default) { users.save(it) } } }
                race(people.map { u -> { users.save(u.copy(disabled = true, projectAdmin = emptySet())) } }) { projects.delete(p) }
                assertEquals(emptyList(), users.byIds(people.map { it.id }).filter { !it.disabled || it.projectAdmin.isNotEmpty() })
            }
        }

    @Test
    fun `an administrator disables agents while another one deletes their team, and the agents stay disabled`() =
        suspendTest {
            repeat(3) {
                val t = team()
                val bots =
                    List(80) {
                        Agent(
                            Ids.new(),
                            "Bot",
                            kind = AgentKind.INTERNAL,
                            actions = setOf(AgentAction.ANALYZE),
                            teams = mapOf(t to TeamRole.MEMBER),
                            createdAt = now,
                            updatedAt = now,
                        )
                    }
                coroutineScope { bots.forEach { launch(Dispatchers.Default) { agentStore.save(it) } } }
                race(bots.map { a -> { agentStore.save(a.copy(enabled = false, teams = emptyMap())) } }) { teams.delete(t) }
                val ids = bots.map { it.id }.toSet()
                assertEquals(emptyList(), agentStore.list().filter { it.id in ids && (it.enabled || it.teams.isNotEmpty()) })
            }
        }

    @Test
    fun `lists keep the order in which people created the items`() =
        suspendTest {
            val t = team()
            val u = user("U1")
            val times = (0 until 12L).map { now.plusSeconds(it) }

            suspend fun <T> inOrder(
                item: suspend (Instant) -> T,
                save: suspend (T) -> Unit,
                list: suspend () -> List<T>,
            ) {
                val items = times.map { item(it) }
                items.reversed().forEach { save(it) }
                assertEquals(items, list().filter { it in items })
            }
            inOrder({ Project(Ids.new(), "P", createdAt = it) }, { projects.save(it) }, { projects.list() })
            inOrder({ Team(Ids.new(), "t-${it.epochSecond}", "T", createdAt = it) }, { teams.save(it) }, { teams.list() })
            inOrder(
                { Agent(Ids.new(), "A", kind = AgentKind.INTERNAL, actions = emptySet(), createdAt = it, updatedAt = it) },
                { agentStore.save(it) },
                { agentStore.list() },
            )
            inOrder(
                { McpServerConfig(Ids.new(), "M", "https://mcp.example.com", createdAt = it) },
                { mcpServers.save(it) },
                { mcpServers.list() },
            )
            inOrder(
                { ChangeRequest(Ids.new(), Scope.ORG, null, "k", "1", "why", requestedBy = Actor.system, createdAt = it) },
                { changeRequests.save(it) },
                { changeRequests.list(null) },
            )
            inOrder({ runbook(t).copy(createdAt = it) }, { runbooks.save(it, null) }, { runbooks.byTeam(t) })
            inOrder({ schedule(t, listOf(u)).copy(createdAt = it) }, { schedules.save(it, null) }, { schedules.byTeam(t) })
            assertEquals(schedules.byTeam(t), schedules.list())
            val s = schedules.list().first().id
            inOrder({ policy(t, s, u).copy(createdAt = it) }, { escalationPolicies.save(it, null) }, { escalationPolicies.byTeam(t) })
        }
}
