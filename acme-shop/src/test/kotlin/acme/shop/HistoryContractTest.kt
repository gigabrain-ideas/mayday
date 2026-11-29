package acme.shop

import kotlinx.coroutines.runBlocking
import mayday.App
import mayday.AppSettings
import mayday.Demo
import mayday.adapters.postgres.Pool
import mayday.adapters.postgres.PostgresStore
import mayday.alerting.AlertFilter
import mayday.alerting.AlertStatus
import mayday.incidents.IncidentFilter
import mayday.incidents.IncidentStatus
import mayday.reporting.ReportQuery
import mayday.adapters.memory.InProcessEventBus
import mayday.shared.domain.model.Page
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The history writer and Mayday agree on the row format: rows written with plain SQL are read back with Mayday's own store
 * adapter and services. A change of Mayday's format fails here.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HistoryContractTest {
    private val db = PostgreSQLContainer(System.getenv("ACME_TEST_POSTGRES_IMAGE") ?: "postgres:18-alpine").apply { start() }

    @AfterAll
    fun stop() = db.stop()

    private fun freshDatabase(): String {
        val name = "t_" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)
        DriverManager.getConnection(db.jdbcUrl, db.username, db.password).use { c -> c.createStatement().use { it.execute("create database $name") } }
        return db.jdbcUrl.substringBeforeLast('/') + "/" + name
    }

    private fun history(url: String) = History({ DriverManager.getConnection(url, db.username, db.password) })

    /** Mayday on [url] with its demo data (teams, people), as the local stack starts it. */
    private fun mayday(url: String): App = 
        PostgresStore(Pool.of(url.also { Flyway.configure().dataSource(it, db.username, db.password).load().migrate() }, db.username, db.password, 4)).ports(InProcessEventBus()).let { ports ->
            val directory = mayday.directory.domain.logic.DirectoryService(ports.projects, ports.teams, ports.clock)
            App(AppSettings(secretKey = "acme-history-test"), ports, directory, mayday.audit.ports.primary.AuditTrail.none,
                mayday.policy.domain.logic.PolicyService(ports.settings, ports.changeRequests, directory, ports.events, ports.clock, mayday.audit.ports.primary.AuditTrail.none, emptyList())).also { runBlocking { Demo.seed(it, directory) } }
        }

    private suspend fun <T> all(page: suspend (String?) -> Page<T>): List<T> {
        val out = ArrayList<T>(); var cursor: String? = null
        do { val p = page(cursor); out += p.items; cursor = p.nextCursor } while (cursor != null)
        return out
    }

    private fun checksum(url: String): String = DriverManager.getConnection(url, db.username, db.password).use { c ->
        c.createStatement().use { st ->
            st.executeQuery("select md5(coalesce((select string_agg(id || doc::text, '' order by id) from incidents), '') || coalesce((select string_agg(id || doc::text, '' order by id) from alerts), '') || coalesce((select string_agg(id || doc::text, '' order by id) from timeline), ''))")
                .use { rs -> rs.next(); rs.getString(1) }
        }
    }

    @Test
    fun `Mayday reads the history with its own adapter, and a second run writes nothing`() = runBlocking {
        val url = freshDatabase()
        val app = mayday(url)
        try {
            val before = all { app.ports.incidents.list(IncidentFilter(), it, 200) }.size
            val r = history(url).write()
            assertTrue(r.written)
            assertEquals(30, r.incidents)

            val incidents = all { app.ports.incidents.list(IncidentFilter(), it, 200) }
            val alerts = all { app.ports.alerts.list(AlertFilter(), it, 500) }
            val acme = incidents.filter { it.labels["app"] == "acme-shop" }
            assertEquals(before + 30, incidents.size)
            assertEquals(30, acme.size)
            for (inc in acme) {
                assertEquals(IncidentStatus.CLOSED, inc.status)
                assertTrue(inc.alertIds.isNotEmpty())
                for (id in inc.alertIds) {
                    val a = alerts.single { it.id == id }
                    assertEquals(inc.id, a.incidentId)
                    assertEquals(AlertStatus.RESOLVED, a.status)
                    assertTrue(!a.firstSeenAt.isAfter(inc.reportedAt))
                }
                assertTrue(app.ports.timeline.list(inc.id).size == 3, "${inc.key} has its timeline")
                assertEquals(inc, app.ports.incidents.byNumber(inc.number), "the number column and the document agree")
            }
            assertEquals(120, alerts.count { it.labels["app"] == "acme-shop" && it.incidentId == null })
            assertTrue(acme.map { it.key }.toSet().size == 30)
            assertTrue(app.ports.incidents.nextNumber() > incidents.maxOf { it.number }, "Mayday's own incidents continue the numbers")

            val admin = app.identity.principalForUser(app.ports.users.byEmail(Demo.ADMIN_EMAIL)!!)
            val report = app.reports.report(admin, ReportQuery(from = Instant.now().minus(Duration.ofDays(61)), to = Instant.now()))
            assertTrue((report.mttrMinutes ?: 0.0) > 0, "reports compute response times over the history")

            val sum = checksum(url)
            assertFalse(history(url).write().written, "the history is complete")
            assertEquals(sum, checksum(url), "a second run changes no row")
        } finally {
            app.stop()
        }
    }

    @Test
    fun `without Mayday's schema and demo teams the writer waits, then names what is missing`() {
        val url = freshDatabase()
        val e = assertFailsWith<IllegalStateException> { history(url).write(wait = Duration.ofSeconds(1)) }
        assertTrue(e.message!!.contains("table teams"), e.message)
        DriverManager.getConnection(url, db.username, db.password).use { c -> assertFalse(c.createStatement().executeQuery("select to_regclass('incidents')").let { it.next(); it.getString(1) != null }) }
    }
}
