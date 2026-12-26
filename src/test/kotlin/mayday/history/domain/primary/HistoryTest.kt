package mayday.history.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.primary.Alerts
import mayday.audit.domain.model.AuditCategory
import mayday.eventually
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.Principal
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.inmemory.TestClock
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@ComponentTest
class HistoryTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val clock: TestClock,
        private val history: History,
        private val alerts: Alerts,
        private val incidents: Incidents,
    ) {
        private suspend fun alert() =
            asCaller(f.member) {
                alerts.ingest(AlertSignal("Disk ${System.nanoTime()}", Severity.SEV4, listOf("checkout")))
            }.alert

        @Test
        fun `an alert keeps who acknowledged, resolved and noted it, in order`() =
            suspendTest {
                val a = alert()
                asCaller(f.member) { alerts.acknowledge(a.id) }
                asCaller(f.lead) { alerts.addUpdate(a.id, "Old logs deleted.") }
                asCaller(f.lead) { alerts.resolve(a.id, "Disk below 80%.") }
                val entries = asCaller(f.viewer) { history.list(Subject.alert(a.id)) }
                assertEquals(
                    listOf(ActivityKind.ALERT, ActivityKind.ACKNOWLEDGED, ActivityKind.NOTE, ActivityKind.RESOLUTION),
                    entries.map { it.kind },
                )
                assertEquals(listOf(f.member.actor.id, f.lead.actor.id, f.lead.actor.id), entries.drop(1).map { it.actor.id })
                assertEquals("Disk below 80%.", entries.last().text)
            }

        @Test
        fun `people and agents report runbook use, tool calls, code runs and analysis`() =
            suspendTest {
                val a = alert()
                asCaller(f.member) { history.report(Subject.alert(a.id), ActivityKind.RUNBOOK_OPENED, "Opened the disk runbook.") }
                asCaller(
                    f.member,
                ) { history.report(Subject.alert(a.id), ActivityKind.RUNBOOK_STEP, "Step 1: deleted old logs.", mapOf("step" to "1")) }
                val agent =
                    Principal(
                        Actor.Agent(Ids.new(), "Ops bot", onBehalfOf = f.memberUser.id),
                        f.memberUser,
                        f.member.role,
                        f.member.scopes,
                        Ids.new(),
                    )
                asCaller(agent) { history.report(Subject.alert(a.id), ActivityKind.TOOL_CALL, "Called df -h.", mapOf("tool" to "shell")) }
                asCaller(agent) { history.report(Subject.alert(a.id), ActivityKind.CODE_RUN, "Ran cleanup.sh: exit 0.") }
                asCaller(agent) { history.report(Subject.alert(a.id), ActivityKind.ANALYSIS, "The log rotation job stopped on Monday.") }
                val reported = asCaller(f.viewer) { history.list(Subject.alert(a.id)) }.filter { it.kind.reported }
                assertEquals(
                    listOf(
                        ActivityKind.RUNBOOK_OPENED,
                        ActivityKind.RUNBOOK_STEP,
                        ActivityKind.TOOL_CALL,
                        ActivityKind.CODE_RUN,
                        ActivityKind.ANALYSIS,
                    ),
                    reported.map {
                        it.kind
                    },
                )
                assertEquals(f.memberUser.id, reported[2].actor.onBehalfOf, "the agent acts on behalf of the person")
                assertEquals(mapOf("step" to "1"), reported[1].data)
            }

        @Test
        fun `nobody reports what Mayday records, viewers only read, and the subject must exist`() =
            suspendTest {
                val a = alert()
                assertFailsWith<Invalid> {
                    asCaller(
                        f.member,
                    ) { history.report(Subject.alert(a.id), ActivityKind.ACKNOWLEDGED, "Acknowledged.") }
                }
                assertFailsWith<Invalid> { asCaller(f.member) { history.report(Subject.alert(a.id), ActivityKind.NOTE, " ") } }
                assertFailsWith<Forbidden> { asCaller(f.viewer) { history.report(Subject.alert(a.id), ActivityKind.NOTE, "Hello") } }
                assertFailsWith<NotFound> { asCaller(f.member) { history.report(Subject.alert(Ids.new()), ActivityKind.NOTE, "Hello") } }
            }

        @Test
        fun `a report dated in the future is recorded at the time it arrives`() =
            suspendTest {
                val a = alert()
                val before = clock.instant()
                val e =
                    asCaller(f.member) {
                        history.report(Subject.alert(a.id), ActivityKind.NOTE, "From the future.", at = before.plus(Duration.ofDays(1)))
                    }
                assertFalse(e.at.isAfter(clock.instant()))
                val past = before.minus(Duration.ofHours(1))
                assertEquals(past, asCaller(f.member) { history.report(Subject.alert(a.id), ActivityKind.NOTE, "Earlier.", at = past) }.at)
            }

        @Test
        fun `a report longer than 20000 characters is refused`() =
            suspendTest {
                val a = alert()
                asCaller(f.member) { history.report(Subject.alert(a.id), ActivityKind.NOTE, "x".repeat(20_000)) }
                assertFailsWith<Invalid> {
                    asCaller(
                        f.member,
                    ) { history.report(Subject.alert(a.id), ActivityKind.NOTE, "x".repeat(20_001)) }
                }
                assertFailsWith<Invalid> {
                    asCaller(f.member) { history.report(Subject.alert(a.id), ActivityKind.NOTE, "x", mapOf("k" to "x".repeat(20_000))) }
                }
            }

        @Test
        fun `the incident timeline is the incident history`() =
            suspendTest {
                val i =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                asCaller(f.member) { history.report(Subject.incident(i.id), ActivityKind.ANALYSIS, "Card processor timeouts.") }
                val timeline = asCaller(f.viewer) { history.list(Subject.incident(i.id)) }
                assertEquals(ActivityKind.STATUS, timeline.first().kind)
                assertEquals(ActivityKind.ANALYSIS, timeline.last().kind)
            }

        @Test
        fun `each history entry goes to the organization audit log`() =
            suspendTest {
                val a = alert()
                asCaller(f.member) { alerts.acknowledge(a.id) }
                val i =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Queue stuck", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
                eventually {
                    f.auditSink.records.any {
                        it.category == AuditCategory.ALERT && it.action == "alert.acknowledged" && it.target?.id == a.id.toString() &&
                            it.actor.id == f.memberUser.id.toString() &&
                            f.team.id.toString() in it.teams
                    } &&
                        f.auditSink.records.any {
                            it.category == AuditCategory.INCIDENT && it.action == "incident.status" &&
                                it.target?.id == i.id.toString()
                        }
                }
                assertTrue(f.auditSink.records.none { it.category == AuditCategory.ALERT && it.details["text"].orEmpty().length > 500 })
            }

        @Test
        fun `a timeline entry follows the rules of a report - no future time and at most 20000 characters`() =
            suspendTest {
                val i =
                    asCaller(f.member) {
                        incidents.declare(NewIncident("Checkout down", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
                    }
                val now = clock.instant()
                asCaller(f.member) {
                    assertEquals(now, incidents.addEntry(i.id, "Future.", at = now.plusSeconds(1)).at)
                    assertEquals(now.minusSeconds(1), incidents.addEntry(i.id, "Past.", at = now.minusSeconds(1)).at)
                    assertEquals(20_000, incidents.addEntry(i.id, "x".repeat(20_000)).text.length)
                    assertFailsWith<Invalid> { incidents.addEntry(i.id, "x".repeat(20_001)) }
                    assertFailsWith<Invalid> { incidents.addEntry(i.id, " ") }
                }
            }
    }
