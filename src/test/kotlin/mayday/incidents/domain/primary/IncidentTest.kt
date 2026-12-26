package mayday.incidents.domain.primary

import kotlinx.serialization.json.jsonObject
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.primary.ToolCalls
import mayday.alerting.domain.primary.Alerts
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.primary.History
import mayday.incidents.domain.model.ActionItem
import mayday.incidents.domain.model.ActionItemInput
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.model.PostmortemInput
import mayday.incidents.domain.model.PostmortemStatus
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.application.mcp.MaydayTools
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.JSON
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ComponentTest
class IncidentTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val history: History,
        private val alerts: Alerts,
        private val identity: Identity,
        private val incidents: Incidents,
        private val incidentsQ: IncidentQueries,
        private val maydayTools: MaydayTools,
        private val tools: ToolCalls,
    ) {
        private val svc get() = incidents

        @Test
        fun `incidents get monotonic keys with the configured prefix`() =
            suspendTest {
                val a = asCaller(f.member) { svc.declare(NewIncident("A", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
                asCaller(f.admin) { f.policy.set(Scope.ORG, null, Keys.INCIDENT_PREFIX, "OPS", Enforcement.NONE) }
                val b = asCaller(f.member) { svc.declare(NewIncident("B", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
                assertEquals("INC-1", a.key)
                assertEquals("OPS-2", b.key)
                assertEquals(b.id, asCaller(f.viewer) { incidentsQ.byRef("OPS-2") }.id)
                assertEquals(b.id, asCaller(f.viewer) { incidentsQ.byRef("2") }.id)
            }

        @Test
        fun `postmortem is mandatory by policy and gets a due date on resolution`() =
            suspendTest {
                val i = asCaller(f.member) { svc.declare(NewIncident("Down", severity = Severity.SEV1, teamIds = listOf(f.team.id))) }
                assertTrue(i.postmortemRequired)
                assertFailsWith<Invalid> { asCaller(f.member) { svc.update(i.id, IncidentPatch(postmortemRequired = false)) } }
                val r = asCaller(f.member) { svc.update(i.id, IncidentPatch(status = IncidentStatus.RESOLVED)) }
                assertNotNull(r.resolvedAt)
                assertNotNull(r.impactEndedAt)
                assertEquals(Duration.ofDays(7), Duration.between(r.resolvedAt, r.postmortemDueAt))
                val low = asCaller(f.member) { svc.declare(NewIncident("Slow", severity = Severity.SEV4, teamIds = listOf(f.team.id))) }
                assertFalse(low.postmortemRequired)
                assertTrue(asCaller(f.member) { svc.update(low.id, IncidentPatch(postmortemRequired = true)) }.postmortemRequired)
            }

        @Test
        fun `reopening clears the resolution time`() =
            suspendTest {
                val i = asCaller(f.member) { svc.declare(NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
                asCaller(f.member) { svc.update(i.id, IncidentPatch(status = IncidentStatus.RESOLVED)) }
                val reopened = asCaller(f.member) { svc.update(i.id, IncidentPatch(status = IncidentStatus.INVESTIGATING)) }
                assertNull(reopened.resolvedAt)
            }

        @Test
        fun `a live list learns that an incident is open and that it is no longer open after a responder resolves it`() =
            suspendTest {
                val events = CopyOnWriteArrayList<DomainEvent>()
                f.events.subscribe { events += it }.use {
                    val i = asCaller(f.member) { svc.declare(NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
                    asCaller(f.member) { svc.update(i.id, IncidentPatch(status = IncidentStatus.RESOLVED)) }
                }
                assertEquals("true", events.single { it.type == "incident.created" }.item["open"])
                assertEquals("false", events.last { it.type == "incident.updated" }.item["open"])
            }

        @Test
        fun `every change is on the timeline`() =
            suspendTest {
                val i = asCaller(f.member) { svc.declare(NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
                asCaller(
                    f.member,
                ) { svc.update(i.id, IncidentPatch(severity = Severity.SEV2, status = IncidentStatus.IDENTIFIED, title = "Y")) }
                asCaller(f.member) { svc.addEntry(i.id, "Rolled back") }
                val kinds = asCaller(f.viewer) { history.list(Subject.incident(i.id)) }.map { it.kind }
                assertEquals(
                    listOf(
                        ActivityKind.STATUS,
                        ActivityKind.ALERT,
                        ActivityKind.STATUS,
                        ActivityKind.SEVERITY,
                        ActivityKind.FIELD,
                        ActivityKind.NOTE,
                    ),
                    kinds,
                )
            }

        @Test
        fun `viewers read but cannot write and stale versions are rejected`() =
            suspendTest {
                val i = asCaller(f.member) { svc.declare(NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
                assertFailsWith<Forbidden> {
                    asCaller(
                        f.viewer,
                    ) { svc.declare(NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
                }
                assertFailsWith<Forbidden> { asCaller(f.viewer) { svc.addEntry(i.id, "hi") } }
                asCaller(f.member) { svc.update(i.id, IncidentPatch(title = "new")) }
                assertFailsWith<Conflict> { asCaller(f.member) { svc.update(i.id, IncidentPatch(title = "stale", version = 1)) } }
            }

        @Test
        fun `incidents need a title and a known team`() =
            suspendTest {
                assertFailsWith<Invalid> {
                    asCaller(
                        f.member,
                    ) { svc.declare(NewIncident(" ", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
                }
                assertFailsWith<NotFound> {
                    asCaller(
                        f.member,
                    ) { svc.declare(NewIncident("X", severity = Severity.SEV3, teamIds = listOf(Ids.new()))) }
                }
                assertFailsWith<Invalid> {
                    asCaller(
                        f.member,
                    ) { svc.declare(NewIncident("X", severity = Severity.SEV3, teamIds = emptyList())) }
                }
            }

        private suspend fun declare(
            title: String = "X",
            commanderId: UUID? = null,
        ) = asCaller(f.member) {
            svc.declare(NewIncident(title, severity = Severity.SEV3, teamIds = listOf(f.team.id), commanderId = commanderId))
        }

        @Test
        fun `every key prefix that an administrator can set finds the incident again`() =
            suspendTest {
                for (prefix in listOf("1OPS", "Ö", "A".repeat(16))) {
                    asCaller(f.admin) { f.policy.set(Scope.ORG, null, Keys.INCIDENT_PREFIX, prefix, Enforcement.NONE) }
                    val i = declare()
                    assertEquals("$prefix-${i.number}", i.key)
                    assertEquals(i.id, asCaller(f.viewer) { incidentsQ.byRef(i.key) }.id, i.key)
                    assertEquals(
                        i.id,
                        asCaller(f.viewer) { incidentsQ.byRef("OLD-${i.number}") }.id,
                        "the prefix is not part of the lookup",
                    )
                }
                for (prefix in listOf("", "A".repeat(17), "A-B")) {
                    assertFailsWith<Invalid> {
                        asCaller(f.admin) { f.policy.set(Scope.ORG, null, Keys.INCIDENT_PREFIX, prefix, Enforcement.NONE) }
                    }
                }
                assertFailsWith<Invalid> { asCaller(f.viewer) { incidentsQ.byRef("A-B-1") } }
            }

        @Test
        fun `a responder names a commander who is a user, and an unknown commander is refused`() =
            suspendTest {
                assertFailsWith<Invalid> { declare(commanderId = Ids.new()) }
                val i = declare(commanderId = f.memberUser.id)
                assertEquals(f.memberUser.id, i.commanderId)
                assertFailsWith<Invalid> { asCaller(f.member) { svc.update(i.id, IncidentPatch(commanderId = Ids.new())) } }
                val next = asCaller(f.member) { svc.update(i.id, IncidentPatch(commanderId = f.teamAdminUser.id)) }
                assertEquals(f.teamAdminUser.id, next.commanderId)
            }

        @Test
        fun `a responder rewrites a postmortem and keeps the status and the finished actions that the text does not name`() =
            suspendTest {
                val i = declare()

                suspend fun write(
                    status: PostmortemStatus?,
                    vararg items: ActionItemInput,
                ) = asCaller(f.member) { svc.savePostmortem(i.id, PostmortemInput(status, "s", actionItems = items.toList())) }.postmortem!!

                val canary = ActionItem("Add a canary")
                assertEquals(PostmortemStatus.DRAFT, write(null, ActionItemInput(canary.text)).status, "a new postmortem is a draft")
                write(PostmortemStatus.PUBLISHED, ActionItemInput(canary.text, done = true))
                val kept = write(null, ActionItemInput(canary.text), ActionItemInput("Alert"))
                assertEquals(PostmortemStatus.PUBLISHED, kept.status)
                assertEquals(listOf(canary.copy(done = true), ActionItem("Alert")), kept.actionItems)
                val changed = write(PostmortemStatus.DRAFT, ActionItemInput(canary.text, done = false))
                assertEquals(PostmortemStatus.DRAFT, changed.status)
                assertEquals(listOf(canary), changed.actionItems)
            }

        @Test
        fun `an agent rewrites the postmortem with set_postmortem and keeps its status and its finished actions`() =
            suspendTest {
                val i = declare()

                suspend fun write(args: String) =
                    maydayTools
                        .call(f.member, "set_postmortem", JSON.parseToJsonElement(args.replace("REF", i.key)).jsonObject, true)
                        .also {
                            assertFalse(it.isError, it.content)
                        }

                write(
                    """{"ref":"REF","summary":"a","status":"PUBLISHED","actionItems":[{"text":"Add a canary","done":true},{"text":"Alert"}]}""",
                )
                write("""{"ref":"REF","summary":"b","actionItems":[{"text":"Add a canary"},{"text":"Alert"},{"text":"New"}]}""")
                val pm = asCaller(f.viewer) { incidentsQ.get(i.id) }.postmortem!!
                assertEquals("b", pm.summary)
                assertEquals(PostmortemStatus.PUBLISHED, pm.status)
                assertEquals(listOf("Add a canary" to true, "Alert" to false, "New" to false), pm.actionItems.map { it.text to it.done })
            }

        @Test
        fun `two teams have the same action, one team finished it, and a rewritten postmortem keeps the action of the other team open`() =
            suspendTest {
                val i = declare()

                suspend fun write(vararg items: ActionItemInput) =
                    asCaller(f.member) { svc.savePostmortem(i.id, PostmortemInput(summary = "s", actionItems = items.toList())) }
                        .postmortem!!
                        .actionItems

                val before =
                    write(ActionItemInput("Add a pool alert", "Checkout", true), ActionItemInput("Add a pool alert", "Payments", false))
                assertEquals(
                    before,
                    write(ActionItemInput("Add a pool alert", "Checkout"), ActionItemInput("Add a pool alert", "Payments")),
                )
                val moved = write(ActionItemInput("Add a pool alert", "SRE"))
                assertEquals(listOf(ActionItem("Add a pool alert", "SRE", false)), moved, "nobody knows which of the two actions moved")
            }

        @Test
        fun `a finished action moves to another team and stays finished, and the same action for one more team starts open`() =
            suspendTest {
                val i = declare()

                suspend fun write(vararg items: ActionItemInput) =
                    asCaller(f.member) { svc.savePostmortem(i.id, PostmortemInput(summary = "s", actionItems = items.toList())) }
                        .postmortem!!
                        .actionItems

                write(ActionItemInput("Add a pool alert", "Checkout", true))
                val moved = ActionItem("Add a pool alert", "SRE", true)
                assertEquals(listOf(moved), write(ActionItemInput("Add a pool alert", "SRE")))
                assertEquals(
                    listOf(moved, ActionItem("Add a pool alert", "Payments", false)),
                    write(ActionItemInput("Add a pool alert", "SRE"), ActionItemInput("Add a pool alert", "Payments")),
                )
            }

        @Test
        fun `a responder lists the open incidents, and a status narrows that list`() =
            suspendTest {
                val investigating = declare("Investigating").id
                val monitoring = declare("Monitoring").id
                val resolved = declare("Resolved").id
                asCaller(f.member) { svc.update(monitoring, IncidentPatch(status = IncidentStatus.MONITORING)) }
                asCaller(f.member) { svc.update(resolved, IncidentPatch(status = IncidentStatus.RESOLVED)) }

                suspend fun list(
                    open: Boolean,
                    vararg statuses: IncidentStatus,
                ) = asCaller(f.viewer) { incidentsQ.list(IncidentFilter(statuses = statuses.toSet(), openOnly = open), null, 10) }
                    .items
                    .map { it.id }

                assertEquals(listOf(resolved, monitoring, investigating), list(open = false))
                assertEquals(listOf(monitoring, investigating), list(open = true))
                assertEquals(listOf(monitoring), list(open = true, IncidentStatus.MONITORING, IncidentStatus.RESOLVED))
                assertEquals(emptyList(), list(open = true, IncidentStatus.RESOLVED), "no incident is open and resolved")
            }
    }
