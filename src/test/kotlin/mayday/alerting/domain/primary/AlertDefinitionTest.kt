package mayday.alerting.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.alerting.domain.model.AlertDefinitionInput
import mayday.alerting.domain.model.AlertSignal
import mayday.eventually
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@ComponentTest
class AlertDefinitionTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val alerts: Alerts,
        private val definitions: AlertDefinitions,
    ) {
        private fun signal(
            labels: Map<String, String>,
            team: String = "",
            source: String = "loki",
        ) = AlertSignal("Disk full", Severity.SEV3, listOf(team), source = source, labels = labels)

        @Test
        fun `a definition gives signals with no team their teams, and its labels make one alert`() =
            suspendTest {
                asCaller(
                    f.lead,
                ) { definitions.create(AlertDefinitionInput("Disk", listOf(f.team.id), "loki", mapOf("job" to "disk"), listOf("host"))) }
                val a = asCaller(f.admin) { alerts.ingest(signal(mapOf("job" to "disk", "host" to "db-1", "pod" to "a"))) }
                assertTrue(a.created)
                assertEquals(listOf(f.team.id), a.alert.teamIds)
                val b = asCaller(f.admin) { alerts.ingest(signal(mapOf("job" to "disk", "host" to "db-1", "pod" to "b"))) }
                assertFalse(b.created, "only the host makes one alert")
                assertEquals(a.alert.id, b.alert.id)
                assertEquals(2, b.alert.count)
                val c = asCaller(f.admin) { alerts.ingest(signal(mapOf("job" to "disk", "host" to "db-2"))) }
                assertNotEquals(a.alert.id, c.alert.id)
                assertFailsWith<Invalid> { asCaller(f.admin) { alerts.ingest(signal(mapOf("job" to "web"))) } }
            }

        @Test
        fun `the team of the signal wins and the most specific definition sets the scope`() =
            suspendTest {
                val broad =
                    asCaller(
                        f.admin,
                    ) { definitions.create(AlertDefinitionInput("Loki", listOf(f.team.id), "loki", groupBy = listOf("job"))) }
                val narrow =
                    asCaller(f.admin) {
                        definitions.create(
                            AlertDefinitionInput(
                                "Loki disk",
                                listOf(f.team.id),
                                "loki",
                                mapOf("job" to "disk"),
                                listOf("host"),
                            ),
                        )
                    }
                assertEquals(narrow.id, definitions.matchFor(signal(mapOf("job" to "disk")))?.id)
                assertEquals(broad.id, definitions.matchFor(signal(mapOf("job" to "web")))?.id)
                assertEquals(null, definitions.matchFor(signal(mapOf("job" to "web"), source = "grafana")))
                val sre = asCaller(f.admin) { alerts.ingest(signal(mapOf("job" to "web"), team = "sre")) }
                assertEquals(listOf(f.other.id), sre.alert.teamIds)
            }

        @Test
        fun `only the leads of each team change a definition, and each change is audited`() =
            suspendTest {
                val input = AlertDefinitionInput("Disk", listOf(f.team.id), "loki", groupBy = listOf("host"))
                assertFailsWith<Forbidden> { asCaller(f.member) { definitions.create(input) } }
                assertFailsWith<Forbidden> { asCaller(f.lead) { definitions.create(input.copy(teamIds = listOf(f.team.id, f.other.id))) } }
                assertFailsWith<Invalid> { asCaller(f.lead) { definitions.create(input.copy(source = "")) } }
                val shared = asCaller(f.admin) { definitions.create(input.copy(teamIds = listOf(f.team.id, f.other.id))) }
                assertFailsWith<Forbidden> { asCaller(f.lead) { definitions.update(shared.id, input, shared.version) } }
                val own = asCaller(f.lead) { definitions.create(input) }
                assertFailsWith<Conflict> { asCaller(f.lead) { definitions.update(own.id, input, own.version + 1) } }
                val changed = asCaller(f.lead) { definitions.update(own.id, input.copy(groupBy = listOf("host", "disk")), own.version) }
                assertEquals(listOf("host", "disk"), changed.groupBy)
                asCaller(f.lead) { definitions.delete(own.id) }
                assertEquals(listOf(shared.id), asCaller(f.viewer) { definitions.list(f.team.id) }.map { it.id })
                eventually { f.auditSink.records.any { it.action == "alert_definition.deleted" && it.target?.id == own.id.toString() } }
            }

        @Test
        fun `an alert with a blank source counts as source api, for its definition and for its duplicates`() =
            suspendTest {
                val direct =
                    asCaller(f.lead) {
                        definitions.create(AlertDefinitionInput("Direct", listOf(f.team.id), "api", groupBy = listOf("host")))
                    }
                val blank = asCaller(f.admin) { alerts.ingest(signal(mapOf("host" to "db-1"), source = " ")) }
                assertEquals(listOf(f.team.id), blank.alert.teamIds, "the definition for the source api takes it")
                assertEquals("api", blank.alert.source)
                val unmatched = signal(mapOf("host" to "db-1"), team = "sre", source = "")
                asCaller(f.lead) { definitions.delete(direct.id) }
                val first = asCaller(f.admin) { alerts.ingest(unmatched) }
                val again = asCaller(f.admin) { alerts.ingest(unmatched.copy(source = "api")) }
                assertEquals(first.alert.id, again.alert.id)
                assertEquals(2, again.alert.count)
            }
    }
