package acme.shop

import kotlinx.coroutines.runBlocking
import mayday.App
import mayday.adapters.demo.Demo
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.ports.secondary.AlertRepository
import mayday.identity.ports.primary.Identity
import mayday.identity.ports.secondary.UserRepository
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.ports.secondary.IncidentRepository
import mayday.incidents.ports.secondary.TimelineRepository
import mayday.reporting.ports.primary.Reports
import mayday.incidents.domain.model.IncidentStatus
import mayday.reporting.domain.model.ReportQuery
import mayday.shared.domain.model.Page
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import java.time.Duration
import java.time.Instant
import org.springframework.cache.CacheManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The history writer and Mayday agree on the row format: rows written with plain SQL are read back with Mayday's own store
 * adapter and services. A change of Mayday's format fails here.
 */
@SpringBootTest(
    classes = [App::class],
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = [
        "spring.grpc.server.port=0", "spring.grpc.server.address=127.0.0.1", "spring.grpc.server.inprocess.name=acme-history",
        "mayday.data-dir=none", "mayday.audit.sinks=none", "mayday.demo=true", "mayday.secret-key=acme-history-test-secret-key-0123456789",
    ],
)
class HistoryContractTest {
    // The history writes rows past Mayday, so the test clears Mayday's caches before it reads them.
    @Autowired private lateinit var caches: CacheManager
    @Autowired private lateinit var incidentStore: IncidentRepository
    @Autowired private lateinit var alertStore: AlertRepository
    @Autowired private lateinit var timelineStore: TimelineRepository
    @Autowired private lateinit var userStore: UserRepository
    @Autowired private lateinit var identity: Identity
    @Autowired private lateinit var reports: Reports

    companion object {
        private val db = PostgreSQLContainer(System.getenv("ACME_TEST_POSTGRES_IMAGE") ?: "postgres:18-alpine").apply { start() }
        private val maydayUrl = freshDatabase()

        fun freshDatabase(): String {
            val name = "t_" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)
            DriverManager.getConnection(db.jdbcUrl, db.username, db.password).use { c -> c.createStatement().use { it.execute("create database $name") } }
            return db.jdbcUrl.substringBeforeLast('/') + "/" + name
        }

        /** Mayday runs on its own database with its demo data (teams, people), as the local stack starts it. */
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) {
            registry.add("mayday.database.url") { maydayUrl }
            registry.add("mayday.database.user") { db.username }
            registry.add("mayday.database.password") { db.password }
        }
    }

    private fun history(url: String) = History({ DriverManager.getConnection(url, db.username, db.password) })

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
        val url = maydayUrl
        val before = all { incidentStore.list(IncidentFilter(), it, 200) }.size
        val r = history(url).write()
        assertTrue(r.written)
        assertEquals(30, r.incidents)
        caches.cacheNames.forEach { caches.getCache(it)?.invalidate() }

        val incidents = all { incidentStore.list(IncidentFilter(), it, 200) }
        val alerts = all { alertStore.list(AlertFilter(), it, 500) }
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
            assertTrue(timelineStore.list(inc.id).size == 3, "${inc.key} has its timeline")
            assertEquals(inc, incidentStore.byNumber(inc.number), "the number column and the document agree")
        }
        assertEquals(120, alerts.count { it.labels["app"] == "acme-shop" && it.incidentId == null })
        assertTrue(acme.map { it.key }.toSet().size == 30)
        assertTrue(incidentStore.nextNumber() > incidents.maxOf { it.number }, "Mayday's own incidents continue the numbers")

        val admin = identity.principalForUser(userStore.byEmail(Demo.ADMIN_EMAIL)!!)
        val report = reports.report(admin, ReportQuery(from = Instant.now().minus(Duration.ofDays(61)), to = Instant.now()))
        assertTrue((report.mttrMinutes ?: 0.0) > 0, "reports compute response times over the history")

        val sum = checksum(url)
        assertFalse(history(url).write().written, "the history is complete")
        assertEquals(sum, checksum(url), "a second run changes no row")
    }

    @Test
    fun `without Mayday's schema and demo teams the writer waits, then names what is missing`() {
        val url = freshDatabase()
        val e = assertFailsWith<IllegalStateException> { history(url).write(wait = Duration.ofSeconds(1)) }
        assertTrue(e.message!!.contains("table teams"), e.message)
        DriverManager.getConnection(url, db.username, db.password).use { c -> assertFalse(c.createStatement().executeQuery("select to_regclass('incidents')").let { it.next(); it.getString(1) != null }) }
    }
}
