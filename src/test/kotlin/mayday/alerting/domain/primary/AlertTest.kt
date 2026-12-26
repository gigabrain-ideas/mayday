package mayday.alerting.domain.primary

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.agents.domain.secondary.ToolCatalog
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.AlertQueries
import mayday.alerting.domain.primary.Alerts
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.primary.History
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.signInAs
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.application.mcp.MaydayTools
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.ITEM_MAX_BYTES
import mayday.shared.domain.model.ITEM_TITLE_CHARS
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.inmemory.TestClock
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ComponentTest
class AlertTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val history: History,
        private val clock: TestClock,
        private val alerts: Alerts,
        private val alertsQ: AlertQueries,
        private val identity: Identity,
        private val incidents: Incidents,
        private val incidentsQ: IncidentQueries,
        private val maydayTools: MaydayTools,
        private val tools: ToolCatalog,
    ) {
        private val svc get() = alerts

        @Test
        fun `the set of teams and the fingerprint identify an open alert, and each team sees it`() =
            suspendTest {
                val both = asCaller(f.admin) { svc.ingest(AlertSignal("Queue lag", Severity.SEV4, listOf("checkout", "sre"))) }
                assertEquals(listOf(f.team.id, f.other.id), both.alert.teamIds)
                val again = asCaller(f.admin) { svc.ingest(AlertSignal("Queue lag", Severity.SEV4, listOf("sre", "checkout"))) }
                assertFalse(again.created, "the order of the teams is not part of the scope")
                assertEquals(both.alert.id, again.alert.id)
                val one = asCaller(f.admin) { svc.ingest(AlertSignal("Queue lag", Severity.SEV4, listOf("checkout"))) }
                assertTrue(one.created, "one of the teams is another scope")
                val seen = asCaller(f.admin) { alertsQ.list(AlertFilter(teamIds = setOf(f.other.id)), null, 100) }.items.map { it.id }
                assertTrue(both.alert.id in seen)
                assertFalse(one.alert.id in seen)
            }

        @Test
        fun `severe alerts open an incident and duplicates only count`() =
            suspendTest {
                val r1 = asCaller(f.member) { svc.ingest(AlertSignal("DB down", Severity.SEV1, listOf("checkout"))) }
                assertTrue(r1.created)
                assertNotNull(r1.incidentKey)
                val r2 = asCaller(f.member) { svc.ingest(AlertSignal("DB down", Severity.SEV1, listOf("checkout"))) }
                assertFalse(r2.created)
                assertEquals(2, r2.alert.count)
                assertEquals(r1.alert.incidentId, r2.alert.incidentId)
            }

        @Test
        fun `every alert change announces the number of firing alerts`() =
            suspendTest {
                val events = CopyOnWriteArrayList<DomainEvent>()
                f.events.subscribe { events += it }
                val a = asCaller(f.member) { svc.ingest(AlertSignal("Disk 80%", Severity.SEV4, listOf("checkout"))) }.alert
                asCaller(f.member) { svc.ingest(AlertSignal("Disk 90%", Severity.SEV4, listOf("checkout"))) }
                asCaller(f.member) { svc.acknowledge(a.id) }
                assertEquals(
                    listOf("1", "2", "1"),
                    events.filter { it.type == "alert.created" || it.type == "alert.updated" }.map { it.data["firing"] },
                )
            }

        @Test
        fun `alert events carry the list row and nothing beyond the allow-list`() =
            suspendTest {
                val events = CopyOnWriteArrayList<DomainEvent>()
                f.events.subscribe { events += it }
                val secret = "s3cret-" + "x".repeat(5_000)
                asCaller(f.member) {
                    svc.ingest(
                        AlertSignal(
                            "Disk ${"é".repeat(400)}",
                            Severity.SEV4,
                            listOf("checkout"),
                            description = secret,
                            labels =
                                mapOf("token" to secret),
                        ),
                    )
                }
                val item = events.single { it.type == "alert.created" }.item
                assertEquals(
                    setOf("id", "title", "severity", "status", "teamIds", "source", "count", "firstSeenAt", "lastSeenAt"),
                    item.keys,
                )
                assertTrue(item.values.none { "s3cret" in it }, "no description or labels in the item")
                assertEquals(ITEM_TITLE_CHARS, item.getValue("title").length)
                assertTrue(item.entries.sumOf { it.key.length + it.value.toByteArray().size } <= ITEM_MAX_BYTES)
            }

        @Test
        fun `minor alerts do not open incidents`() =
            suspendTest {
                assertNull(asCaller(f.member) { svc.ingest(AlertSignal("Disk 70%", Severity.SEV4, listOf("checkout"))) }.incidentKey)
            }

        @Test
        fun `resolve signals resolve and a quick refire reopens the same alert`() =
            suspendTest {
                val a =
                    asCaller(
                        f.member,
                    ) { svc.ingest(AlertSignal("Flappy", Severity.SEV3, listOf("checkout"), fingerprint = "fp1")) }.alert
                val resolved =
                    asCaller(
                        f.member,
                    ) {
                        svc.ingest(
                            AlertSignal("Flappy", Severity.SEV3, listOf("checkout"), fingerprint = "fp1", status = AlertStatus.RESOLVED),
                        )
                    }
                assertEquals(AlertStatus.RESOLVED, resolved.alert.status)
                val again = asCaller(f.member) { svc.ingest(AlertSignal("Flappy", Severity.SEV3, listOf("checkout"), fingerprint = "fp1")) }
                assertEquals(a.id, again.alert.id)
                assertEquals(AlertStatus.FIRING, again.alert.status)
            }

        @Test
        fun `an alert that fires again more than an hour after its resolve opens a new alert`() =
            suspendTest {
                val signal = AlertSignal("Flappy", Severity.SEV3, listOf("checkout"), fingerprint = "fp1")
                val first = asCaller(f.member) { svc.ingest(signal) }.alert
                asCaller(f.member) { svc.ingest(signal.copy(status = AlertStatus.RESOLVED)) }
                clock.advance(Duration.ofMinutes(61))
                val again = asCaller(f.member) { svc.ingest(signal) }
                assertTrue(again.created)
                assertNotEquals(first.id, again.alert.id)
            }

        @Test
        fun `a repeat at a lower severity keeps the alert severe and a repeat at a higher severity raises it`() =
            suspendTest {
                val signal = AlertSignal("Latency", Severity.SEV3, listOf("checkout"), fingerprint = "lat")
                asCaller(f.member) { svc.ingest(signal) }
                assertEquals(Severity.SEV3, asCaller(f.member) { svc.ingest(signal.copy(severity = Severity.SEV4)) }.alert.severity)
                assertEquals(Severity.SEV2, asCaller(f.member) { svc.ingest(signal.copy(severity = Severity.SEV2)) }.alert.severity)
            }

        @Test
        fun `a monitoring system that sends the same labels in another order makes one alert`() =
            suspendTest {
                val first =
                    asCaller(f.member) {
                        svc.ingest(
                            AlertSignal(
                                "CPU",
                                Severity.SEV3,
                                listOf("checkout"),
                                labels =
                                    linkedMapOf(
                                        "host" to "db-1",
                                        "dc" to "fra",
                                    ),
                            ),
                        )
                    }.alert
                val again =
                    asCaller(f.member) {
                        svc.ingest(
                            AlertSignal(
                                "CPU",
                                Severity.SEV3,
                                listOf("checkout"),
                                labels =
                                    linkedMapOf(
                                        "dc" to "fra",
                                        "host" to "db-1",
                                    ),
                            ),
                        )
                    }
                assertEquals(first.id, again.alert.id)
                assertEquals(2, again.alert.count)
            }

        @Test
        fun `a repeat with a script link keeps the web link of the runbook`() =
            suspendTest {
                val signal =
                    AlertSignal(
                        "Disk",
                        Severity.SEV3,
                        listOf("checkout"),
                        fingerprint = "disk",
                        runbookUrl = "https://wiki.example.com/disk",
                    )
                asCaller(f.member) { svc.ingest(signal) }
                val again = asCaller(f.member) { svc.ingest(signal.copy(runbookUrl = "javascript:alert(1)")) }.alert
                assertEquals("https://wiki.example.com/disk", again.runbookUrl)
            }

        @Test
        fun `an MCP client acknowledges and resolves an alert only after an administrator turns on MCP writes`() =
            suspendTest {
                val a = asCaller(f.member) { svc.ingest(AlertSignal("Queue lag", Severity.SEV3, listOf("checkout"))) }.alert
                val args = buildJsonObject { put("id", a.id.toString()) }
                for (tool in listOf("acknowledge_alert", "resolve_alert")) {
                    assertEquals("forbidden", maydayTools.call(f.member, tool, args, internal = false).code, tool)
                }
                assertEquals(AlertStatus.FIRING, asCaller(f.member) { alertsQ.get(a.id) }.status)
                asCaller(f.admin) { f.policy.set(Scope.ORG, null, Keys.MCP_WRITE, "true", Enforcement.NONE) }
                assertFalse(maydayTools.call(f.member, "acknowledge_alert", args, internal = false).isError)
                assertEquals(AlertStatus.ACKNOWLEDGED, asCaller(f.member) { alertsQ.get(a.id) }.status)
            }

        @Test
        fun `a declared incident raises one linked alert for each responder team`() =
            suspendTest {
                val inc =
                    asCaller(
                        f.member,
                    ) {
                        incidents.declare(
                            NewIncident("Checkout returns errors", "5xx on pay", Severity.SEV2, listOf(f.team.id, f.other.id)),
                        )
                    }
                val raised = asCaller(f.admin) { alertsQ.list(AlertFilter(), null, 100) }.items
                assertEquals(setOf(f.team.id, f.other.id), raised.flatMap { it.teamIds }.toSet())
                assertEquals(raised.map { it.id }.toSet(), inc.alertIds.toSet())
                raised.forEach {
                    assertEquals(inc.id, it.incidentId)
                    assertEquals(AlertStatus.FIRING, it.status)
                    assertEquals(Severity.SEV2, it.severity)
                    assertEquals("mayday", it.source)
                    assertEquals("${inc.key}: Checkout returns errors", it.title)
                }
                assertEquals(2, asCaller(f.admin) { history.list(Subject.incident(inc.id)) }.count { it.kind == ActivityKind.ALERT })
            }

        @Test
        fun `a team added before anybody acknowledges gets a linked alert`() =
            suspendTest {
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                val next = asCaller(f.member) { incidents.update(inc.id, IncidentPatch(teamIds = listOf(f.team.id, f.other.id))) }
                assertEquals(2, next.version, "the incident is written once with the new link")
                val added = asCaller(f.admin) { alertsQ.list(AlertFilter(), null, 100) }.items.single { it.teamIds == listOf(f.other.id) }
                assertEquals(inc.alertIds + added.id, next.alertIds)
                assertEquals(AlertStatus.FIRING, added.status)
                assertEquals(inc.id, added.incidentId)
                assertEquals(
                    2,
                    asCaller(f.admin) { history.list(Subject.incident(inc.id)) }
                        .count { it.kind == ActivityKind.ALERT },
                )
            }

        @Test
        fun `a team added after the incident is acknowledged gets no alert`() =
            suspendTest {
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                asCaller(f.member) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.IDENTIFIED)) }
                val next = asCaller(f.member) { incidents.update(inc.id, IncidentPatch(teamIds = listOf(f.team.id, f.other.id))) }
                assertEquals(inc.alertIds, next.alertIds)
                assertTrue(asCaller(f.admin) { alertsQ.list(AlertFilter(), null, 100) }.items.none { f.other.id in it.teamIds })
            }

        @Test
        fun `a team added after one of the incident alerts is acknowledged gets no alert`() =
            suspendTest {
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                asCaller(f.member) { svc.acknowledge(inc.alertIds.single()) }
                val next = asCaller(f.member) { incidents.update(inc.id, IncidentPatch(teamIds = listOf(f.team.id, f.other.id))) }
                assertEquals(inc.alertIds, next.alertIds)
            }

        @Test
        fun `a team removed and added again gets no second alert`() =
            suspendTest {
                val inc =
                    asCaller(f.member) {
                        incidents.declare(
                            NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id, f.other.id)),
                        )
                    }
                asCaller(f.member) { incidents.update(inc.id, IncidentPatch(teamIds = listOf(f.team.id))) }
                val next = asCaller(f.member) { incidents.update(inc.id, IncidentPatch(teamIds = listOf(f.team.id, f.other.id))) }
                assertEquals(inc.alertIds.toSet(), next.alertIds.toSet())
                assertEquals(2, asCaller(f.admin) { alertsQ.list(AlertFilter(), null, 100) }.items.size)
            }

        @Test
        fun `a team added in the same change that acknowledges the incident gets no alert`() =
            suspendTest {
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                val next =
                    asCaller(
                        f.member,
                    ) {
                        incidents.update(
                            inc.id,
                            IncidentPatch(status = IncidentStatus.IDENTIFIED, teamIds = listOf(f.team.id, f.other.id)),
                        )
                    }
                assertEquals(inc.alertIds, next.alertIds)
            }

        @Test
        fun `a team added to a closed incident gets no alert`() =
            suspendTest {
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                asCaller(f.member) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.RESOLVED)) }
                val next = asCaller(f.member) { incidents.update(inc.id, IncidentPatch(teamIds = listOf(f.team.id, f.other.id))) }
                assertEquals(inc.alertIds, next.alertIds)
            }

        @Test
        fun `a team added with a stale version gets a conflict and no alert`() =
            suspendTest {
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                asCaller(f.member) { incidents.update(inc.id, IncidentPatch(title = "Checkout returns 500")) }
                assertFailsWith<Conflict> {
                    asCaller(
                        f.member,
                    ) { incidents.update(inc.id, IncidentPatch(teamIds = listOf(f.team.id, f.other.id), version = inc.version)) }
                }
                assertTrue(asCaller(f.admin) { alertsQ.list(AlertFilter(), null, 100) }.items.none { f.other.id in it.teamIds })
            }

        @Test
        fun `a team added to an incident that an alert opened gets a linked alert`() =
            suspendTest {
                val r = asCaller(f.member) { svc.ingest(AlertSignal("DB down", Severity.SEV1, listOf("checkout"))) }
                val next =
                    asCaller(f.member) { incidents.update(r.alert.incidentId!!, IncidentPatch(teamIds = listOf(f.team.id, f.other.id))) }
                assertEquals(2, next.alertIds.size)
                assertEquals(listOf(f.other.id), asCaller(f.admin) { alertsQ.get(next.alertIds.last()) }.teamIds)
            }

        @Test
        fun `an incident that an alert opens raises no second alert`() =
            suspendTest {
                val r = asCaller(f.member) { svc.ingest(AlertSignal("DB down", Severity.SEV1, listOf("checkout"))) }
                assertEquals(listOf(r.alert.id), asCaller(f.admin) { alertsQ.list(AlertFilter(), null, 100) }.items.map { it.id })
                assertEquals(listOf(r.alert.id), asCaller(f.admin) { incidentsQ.get(r.alert.incidentId!!) }.alertIds)
            }

        @Test
        fun `a refused declaration raises no alert`() =
            suspendTest {
                assertFailsWith<Forbidden> {
                    asCaller(f.viewer) { incidents.declare(NewIncident("x", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                }
                assertTrue(asCaller(f.admin) { alertsQ.list(AlertFilter(), null, 100) }.items.isEmpty())
            }

        @Test
        fun `ingest needs an ingest or write scope`() =
            suspendTest {
                val p = identity.signInAs(f.memberUser, setOf(TokenScope.READ))
                assertFailsWith<Forbidden> { asCaller(p) { svc.ingest(AlertSignal("x", Severity.SEV3, listOf("checkout"))) } }
            }

        /** A severe alert from [by]: the key of the incident that it opens, or null. The alert is always kept. */
        private suspend fun severeAlertFrom(
            by: Principal,
            title: String,
        ): String? {
            val r = asCaller(by) { svc.ingest(AlertSignal(title, Severity.SEV1, listOf("checkout"))) }
            assertEquals(AlertStatus.FIRING, asCaller(f.viewer) { alertsQ.get(r.alert.id) }.status)
            return r.incidentKey
        }

        @Test
        fun `the built-in agent on an automatic run sends a severe alert and the alert opens no incident`() =
            suspendTest {
                val scopes = setOf(TokenScope.READ, TokenScope.WRITE)
                val alone = Principal(Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent"), null, OrgRole.MEMBER, scopes, Ids.new())
                assertNull(severeAlertFrom(alone, "Pool exhausted"))
                assertTrue(asCaller(f.viewer) { incidentsQ.list(IncidentFilter(), null, 10) }.items.isEmpty())

                val forPerson =
                    alone.copy(actor = Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent", onBehalfOf = f.memberUser.id), user = f.memberUser)
                assertEquals("INC-1", severeAlertFrom(forPerson, "Cache down"), "a run on behalf of a person opens one")
                val external = alone.copy(actor = Actor.Agent(Ids.new(), "Watcher"), runId = null)
                assertEquals("INC-2", severeAlertFrom(external, "Queue down"), "an external agent opens one")
            }

        @Test
        fun `a warning opens no incident, and the same alert opens one when it fires again as critical`() =
            suspendTest {
                val warning = AlertSignal("Pool exhausted", Severity.SEV3, listOf("checkout"), source = "grafana", fingerprint = "pool")
                assertNull(asCaller(f.member) { svc.ingest(warning) }.incidentKey)
                clock.advance(Duration.ofMinutes(30))
                val critical = asCaller(f.member) { svc.ingest(warning.copy(severity = Severity.SEV1)) }
                assertEquals(Severity.SEV1, critical.alert.severity)
                assertNull(
                    asCaller(f.member) { svc.ingest(warning.copy(severity = Severity.SEV1)) }.incidentKey,
                    "the next repeat only counts",
                )
                val incident = asCaller(f.viewer) { incidentsQ.list(IncidentFilter(), null, 10) }.items.single()
                assertEquals(critical.incidentKey, incident.key)
                assertEquals(critical.alert.incidentId, incident.id)
                assertEquals(listOf(critical.alert.id), incident.alertIds)
                assertEquals(clock.instant(), incident.discoveredAt, "the incident starts when the alert becomes critical")
            }

        @Test
        fun `a member links a warning to an incident, and the warning opens no second incident when it becomes critical`() =
            suspendTest {
                val inc =
                    asCaller(f.member) {
                        incidents.declare(NewIncident("Checkout slow", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
                    }
                val warning = AlertSignal("Pool exhausted", Severity.SEV3, listOf("checkout"), fingerprint = "pool")
                val alert = asCaller(f.member) { svc.ingest(warning) }.alert
                asCaller(f.member) { svc.linkIncident(alert.id, inc.id) }
                val critical = asCaller(f.member) { svc.ingest(warning.copy(severity = Severity.SEV1)) }
                assertEquals(inc.id, critical.alert.incidentId)
                assertEquals(listOf(inc.id), asCaller(f.viewer) { incidentsQ.list(IncidentFilter(), null, 10) }.items.map { it.id })
            }

        @Test
        fun `the built-in agent on an automatic run raises a warning to critical and the alert opens no incident`() =
            suspendTest {
                val scopes = setOf(TokenScope.READ, TokenScope.WRITE)
                val alone = Principal(Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent"), null, OrgRole.MEMBER, scopes, Ids.new())
                val warning = AlertSignal("Pool exhausted", Severity.SEV3, listOf("checkout"), fingerprint = "pool")
                asCaller(f.member) { svc.ingest(warning) }
                assertNull(asCaller(alone) { svc.ingest(warning.copy(severity = Severity.SEV1)) }.incidentKey)
                assertTrue(asCaller(f.viewer) { incidentsQ.list(IncidentFilter(), null, 10) }.items.isEmpty())
            }

        @Test
        fun `the built-in agent alone reports a severe alert, monitoring reports the same alert, and one incident opens`() =
            suspendTest {
                val scopes = setOf(TokenScope.READ, TokenScope.WRITE)
                val alone = Principal(Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent"), null, OrgRole.MEMBER, scopes, Ids.new())
                val severe = AlertSignal("Pool exhausted", Severity.SEV1, listOf("checkout"), fingerprint = "pool")
                assertNull(asCaller(alone) { svc.ingest(severe) }.incidentKey)
                assertNull(asCaller(f.viewer) { alertsQ.list(AlertFilter(), null, 10) }.items.single().incidentId)

                val seen = asCaller(f.member) { svc.ingest(severe) }
                assertNull(asCaller(f.member) { svc.ingest(severe) }.incidentKey, "the next repeat only counts")
                val incident = asCaller(f.viewer) { incidentsQ.list(IncidentFilter(), null, 10) }.items.single()
                assertEquals(incident.key, seen.incidentKey)
                assertEquals(listOf(seen.alert.id), incident.alertIds)
                assertEquals(incident.id, asCaller(f.viewer) { alertsQ.list(AlertFilter(), null, 10) }.items.single().incidentId)
            }

        @Test
        fun `a member links an alert to an incident, the incident shows the alert and its open page hears of it`() =
            suspendTest {
                val inc =
                    asCaller(f.member) {
                        incidents.declare(NewIncident("Checkout down", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
                    }
                val a = asCaller(f.member) { svc.ingest(AlertSignal("Disk 80%", Severity.SEV4, listOf("checkout"))) }.alert
                val events = CopyOnWriteArrayList<DomainEvent>()
                f.events.subscribe { events += it }
                asCaller(f.member) { svc.linkIncident(a.id, inc.id) }
                val linked = asCaller(f.viewer) { incidentsQ.get(inc.id) }
                assertEquals((inc.alertIds + a.id).toSet(), linked.alertIds.toSet())
                assertEquals("Alert linked: Disk 80%", asCaller(f.viewer) { history.list(Subject.incident(inc.id)) }.last().text)
                assertEquals(listOf("incident.timeline"), events.filter { it.subjectId == inc.id }.map { it.type })
                assertEquals(inc.version, linked.version, "the link is on the alert, so the incident does not change")
            }
    }
