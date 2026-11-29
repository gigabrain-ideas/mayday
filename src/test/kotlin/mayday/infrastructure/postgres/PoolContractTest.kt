package mayday.infrastructure.postgres

import mayday.infrastructure.testcontainers.Postgres
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mayday.shared.domain.model.Unavailable
import mayday.alerting.domain.model.AlertFilter
import mayday.shared.domain.model.CriticalWork

/** The pool rules that keep database connections short under load (no long-running connections). */
class PoolContractTest {
    private val db = Postgres

    @Test
    fun `a statement that runs longer than the statement timeout is cancelled by the server and is unavailable`() = runBlocking {
        Pool.of(db.jdbcUrl, db.username, db.password, 1).use { pool ->
            val start = System.nanoTime()
            assertFailsWith<Unavailable> { pool.withConnection { c -> c.createStatement().use { it.execute("select pg_sleep(10)") } } }
            assertTrue(ms(start) < 4_500, "cancelled after ${ms(start)} ms")
        }
    }

    @Test
    fun `a caller that finds no free connection fails fast with unavailable`() = runBlocking {
        Pool.of(db.jdbcUrl, db.username, db.password, 1).use { pool ->
            coroutineScope {
                val holder = async { pool.withConnection { c -> c.createStatement().use { it.execute("select pg_sleep(2.8)") } } }
                delay(300)
                val start = System.nanoTime()
                assertFailsWith<Unavailable> { pool.withConnection { } }
                assertTrue(ms(start) < 2_500, "failed after ${ms(start)} ms")
                holder.await()
            }
        }
        Unit
    }

    @Test
    fun `each borrow reports how long it held the connection`() = runBlocking {
        val holds = CopyOnWriteArrayList<Long>()
        Pool.of(db.jdbcUrl, db.username, db.password, 2, holdTimer = { holds += it }).use { pool ->
            repeat(5) { pool.withConnection { c -> c.createStatement().use { it.execute("select 1") } } }
        }
        assertEquals(5, holds.size)
        assertTrue(holds.all { it in 1..1_000_000_000 }, "holds $holds")
    }

    @Test
    fun `an error in the statement itself stays the same error`() = runBlocking {
        Pool.of(db.jdbcUrl, db.username, db.password, 1).use { pool ->
            val e = assertFailsWith<java.sql.SQLException> { pool.withConnection { c -> c.createStatement().use { it.execute("select * from no_such_table") } } }
            assertEquals("42P01", e.sqlState)
        }
    }

    @Test
    fun `critical work gets a connection when reads hold all the others`() = runBlocking {
        Pool.of(db.jdbcUrl, db.username, db.password, 5).use { pool ->
            coroutineScope {
                val reads = List(4) { async { pool.withConnection { c -> c.createStatement().use { it.execute("select pg_sleep(2.5)") } } } }
                delay(300)
                assertFailsWith<Unavailable> { pool.withConnection { } }
                val start = System.nanoTime()
                kotlinx.coroutines.withContext(CriticalWork) { pool.withConnection { c -> c.createStatement().use { it.execute("select 1") } } }
                assertTrue(ms(start) < 500, "critical work waited ${ms(start)} ms")
                reads.awaitAll()
            }
        }
        Unit
    }

    @Test
    fun `list queries keep working while every report connection is busy`() = runBlocking {
        val url = db.migratedSchema()
        val reports = Pool.of(url, db.username, db.password, 1, statementTimeout = "15s")
        val main = Pool.of(url, db.username, db.password, 2)
        val store = PostgresStore(main, reports)
        try {
            coroutineScope {
                val busy = async { reports.withConnection { c -> c.createStatement().use { it.execute("select pg_sleep(2)") } } }
                delay(300)
                val start = System.nanoTime()
                store.alerts.list(AlertFilter(), null, 50)
                assertTrue(ms(start) < 500, "list waited ${ms(start)} ms for a report")
                busy.await()
            }
        } finally {
            main.close(); reports.close()
        }
        Unit
    }

    private fun ms(startNs: Long) = (System.nanoTime() - startNs) / 1_000_000
}
