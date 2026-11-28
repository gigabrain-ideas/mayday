package mayday.contract

import mayday.App
import mayday.AppSettings
import mayday.Demo
import mayday.DemoData
import mayday.Ports
import mayday.adapters.postgres.PostgresStore
import mayday.alerting.AlertFilter
import mayday.alerting.AlertStatus
import mayday.incidents.IncidentFilter
import mayday.incidents.IncidentStatus
import mayday.reporting.ReportQuery
import mayday.shared.InProcessEventBus
import mayday.shared.Page
import mayday.suspendTest
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** demo-data writes the Acme Shop history straight to PostgreSQL, idempotently; Mayday then reads it like its own data. */
class DemoDataContractTest {
    private fun app(pool: mayday.adapters.postgres.Pool = TestDatabase.instance.freshSchema()) =
        App(AppSettings(secretKey = "demo-data-test"), Ports.postgres(PostgresStore(pool), InProcessEventBus()))

    /** Every demo row: incidents, alerts, timeline entries, users, teams, schedules, policies, escalations. */
    private data class Snapshot(val incidents: Map<String, mayday.incidents.Incident>, val alerts: Map<String, mayday.alerting.Alert>,
                                val timeline: Map<String, mayday.incidents.TimelineEntry>, val users: Map<String, mayday.identity.User>,
                                val teams: Set<String>, val schedules: Set<String>, val escalations: Set<String>)

    private suspend fun snapshot(app: App): Snapshot {
        val incidents = all { app.ports.incidents.list(IncidentFilter(), it, 200) }
        val alerts = all { app.ports.alerts.list(AlertFilter(), it, 500) }
        return Snapshot(
            incidents.associateBy { it.id }, alerts.associateBy { it.id },
            incidents.flatMap { app.ports.timeline.list(it.id) }.associateBy { it.id },
            listOf("admin", "ana", "sam", "lee", "vic").mapNotNull { app.ports.users.byEmail("$it@example.com") }.associateBy { it.id },
            app.ports.teams.list().map { it.id }.toSet(), app.ports.schedules.list().map { it.id }.toSet(),
            alerts.mapNotNull { app.ports.escalations.get(it.id)?.id }.toSet(),
        )
    }

    private fun sql(pool: mayday.adapters.postgres.Pool, vararg statements: String) =
        pool.dataSource.connection.use { c -> c.createStatement().use { st -> statements.forEach { st.execute(it) } } }

    private suspend fun <T> all(page: suspend (String?) -> Page<T>): List<T> {
        val out = ArrayList<T>(); var cursor: String? = null
        do { val p = page(cursor); out += p.items; cursor = p.nextCursor } while (cursor != null)
        return out
    }

    @Test
    fun `the dataset is written once and Mayday reads it, with past alerts linked to past incidents`() = suspendTest {
        val app = app()
        try {
            assertTrue(DemoData.write(app))
            assertTrue(DemoData.write(app), "a second run finds the dataset complete")

            val incidents = all { app.ports.incidents.list(IncidentFilter(), it, 200) }
            val alerts = all { app.ports.alerts.list(AlertFilter(), it, 500) }
            val closed = incidents.filter { it.status == IncidentStatus.CLOSED }
            assertEquals(46, closed.size)
            assertEquals(1, incidents.count { it.status.open })
            for (inc in closed) {
                assertTrue(inc.alertIds.isNotEmpty(), "${inc.key} has the alerts that opened it")
                for (id in inc.alertIds) {
                    val a = alerts.single { it.id == id }
                    assertEquals(inc.id, a.incidentId)
                    assertEquals(AlertStatus.RESOLVED, a.status)
                    assertEquals(Demo.APP, a.labels["app"])
                    assertTrue(!a.firstSeenAt.isAfter(inc.reportedAt), "the alert came before the incident")
                }
            }
            assertTrue(alerts.count { it.incidentId == null && it.status == AlertStatus.RESOLVED } >= 120, "noise alerts without an incident")
            assertEquals(4, alerts.count { it.labels["service"] == "mayday" }, "Mayday's own earlier alerts")
            assertTrue(alerts.any { it.status == AlertStatus.FIRING }, "open alerts for the live view")
            assertTrue(alerts.map { it.source }.toSet().containsAll(setOf("grafana", "sentry", "cloudwatch")))

            val admin = app.identity.principalForUser(assertNotNull(app.ports.users.byEmail(Demo.ADMIN_EMAIL)))
            val now = Instant.now()
            val report = app.reports.report(admin, ReportQuery(from = now.minus(Duration.ofDays(61)), to = now))
            assertTrue(report.mttrMinutes != null && report.mttrMinutes!! > 0, "reports compute response times from the history")
            assertTrue((report.mttaMinutes ?: 0.0) > 0)

            val next = app.ports.incidents.nextNumber()
            assertTrue(next > incidents.maxOf { it.number }, "live incidents continue the numbers")
        } finally {
            app.stop()
        }
    }

    @Test
    fun `on an empty database the first run writes the dataset and a second run changes nothing`() = suspendTest {
        val app = app()
        try {
            assertTrue(DemoData.write(app))
            val first = snapshot(app)
            assertTrue(DemoData.write(app))
            assertEquals(first, snapshot(app), "the same rows, with the same ids, times and numbers")
            assertEquals(first.incidents.size, first.incidents.values.map { it.key }.toSet().size)
        } finally {
            app.stop()
        }
    }

    @Test
    fun `a run that stopped halfway is completed with the same records and no duplicates`() = suspendTest {
        val pool = TestDatabase.instance.freshSchema()
        val app = app(pool)
        try {
            DemoData.write(app)
            val complete = snapshot(app)
            // What a run that stopped halfway leaves: the later incidents, their timeline, some alerts and escalations are missing.
            val keep = complete.incidents.values.sortedBy { it.number }.take(20).map { it.id }
            val missing = complete.incidents.keys - keep.toSet()
            val inList = missing.joinToString(",") { "'$it'" }
            sql(pool,
                "delete from incidents where id in ($inList)",
                "delete from timeline where incident_id in ($inList)",
                "delete from alerts where id in (select id from alerts order by id limit 80)",
                "delete from escalations",
            )
            assertTrue(snapshot(app).alerts.size < complete.alerts.size)

            assertTrue(DemoData.write(app))
            val again = snapshot(app)
            assertEquals(complete.alerts, again.alerts)
            assertEquals(complete.timeline, again.timeline)
            assertEquals(complete.users, again.users)
            assertEquals(complete.escalations, again.escalations)
            assertEquals(complete.incidents.keys, again.incidents.keys, "the same incidents, none twice")
            for ((id, inc) in again.incidents) {
                val before = complete.incidents.getValue(id)
                if (id in keep) assertEquals(before, inc) else assertEquals(before.copy(number = inc.number, key = inc.key), inc, "only the number of a recreated incident is new")
            }
            assertEquals(again.incidents.size, again.incidents.values.map { it.key }.toSet().size)
        } finally {
            app.stop()
        }
    }

    @Test
    fun `a database with incidents the demo did not write gets nothing`() = suspendTest {
        val app = app()
        try {
            val owner = mayday.identity.User(mayday.shared.Ids.new(), "owner@example.com", "Owner", mayday.identity.OrgRole.ADMIN, createdAt = Instant.now())
                .also { app.ports.users.save(it) }
            val team = app.directory.createTeam("Ops", "ops", null)
            app.incidents.declare(app.identity.principalForUser(owner), mayday.incidents.NewIncident("Real outage", severity = mayday.shared.Severity.SEV3, teamIds = listOf(team.id)))
            val alertsBefore = all { app.ports.alerts.list(AlertFilter(), it, 500) }.size
            assertFalse(DemoData.write(app))
            assertEquals(1, all { app.ports.incidents.list(IncidentFilter(), it, 200) }.size)
            assertEquals(alertsBefore, all { app.ports.alerts.list(AlertFilter(), it, 500) }.size)
            assertEquals(null, app.ports.users.byEmail(Demo.ADMIN_EMAIL))
        } finally {
            app.stop()
        }
    }

    @Test
    fun `without the story the dataset stays as the load test seed expects`() = suspendTest {
        val app = app()
        try {
            Demo.seed(app, story = false)
            val alerts = all { app.ports.alerts.list(AlertFilter(), it, 500) }
            assertEquals(4, alerts.size, "one alert of the current incident and three open alerts, as before the story")
            assertTrue(all { app.ports.incidents.list(IncidentFilter(), it, 200) }.filter { it.status == IncidentStatus.CLOSED }.all { it.alertIds.isEmpty() })
        } finally {
            app.stop()
        }
    }

    @Test
    fun `the command needs a PostgreSQL URL`() {
        assertEquals(2, DemoData.main(emptyMap()))
    }
}
