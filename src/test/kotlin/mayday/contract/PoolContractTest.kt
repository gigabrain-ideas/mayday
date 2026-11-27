package mayday.contract

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mayday.adapters.postgres.Pool
import mayday.shared.Unavailable
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The pool rules that keep database connections short under load (no long-running connections). */
class PoolContractTest {
    private val db = TestDatabase.instance

    @Test
    fun `a statement that runs longer than the statement timeout is cancelled by the server and is unavailable`() = runBlocking {
        Pool.of(db.jdbc, db.user, db.password, 1).use { pool ->
            val start = System.nanoTime()
            assertFailsWith<Unavailable> { pool.withConnection { c -> c.createStatement().use { it.execute("select pg_sleep(10)") } } }
            assertTrue(ms(start) < 4_500, "cancelled after ${ms(start)} ms")
        }
    }

    @Test
    fun `a caller that finds no free connection fails fast with unavailable`() = runBlocking {
        Pool.of(db.jdbc, db.user, db.password, 1).use { pool ->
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
        Pool.of(db.jdbc, db.user, db.password, 2, holdTimer = { holds += it }).use { pool ->
            repeat(5) { pool.withConnection { c -> c.createStatement().use { it.execute("select 1") } } }
        }
        assertEquals(5, holds.size)
        assertTrue(holds.all { it in 1..1_000_000_000 }, "holds $holds")
    }

    @Test
    fun `an error in the statement itself stays the same error`() = runBlocking {
        Pool.of(db.jdbc, db.user, db.password, 1).use { pool ->
            val e = assertFailsWith<java.sql.SQLException> { pool.withConnection { c -> c.createStatement().use { it.execute("select * from no_such_table") } } }
            assertEquals("42P01", e.sqlState)
        }
    }

    private fun ms(startNs: Long) = (System.nanoTime() - startNs) / 1_000_000
}
