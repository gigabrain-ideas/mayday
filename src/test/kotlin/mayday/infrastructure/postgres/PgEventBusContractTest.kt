package mayday.infrastructure.postgres

import com.zaxxer.hikari.HikariDataSource
import mayday.infrastructure.testcontainers.Postgres
import org.springframework.boot.jdbc.DataSourceBuilder
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import mayday.eventually
import mayday.shared.domain.model.DomainEvent
import mayday.shared.ports.secondary.EventBus
import mayday.suspendTest

/** Domain events reach every replica. A replica that lost its LISTEN connection is told to drop what it cached. */
class PgEventBusContractTest {
    private val db = Postgres
    private val connection = PostgresConnection(db.jdbcUrl, db.username, db.password)
    private val pools = listOf(pool(), pool())
    private val buses = pools.map { PgEventBus(it, connection) }

    private fun pool() = DataSourceBuilder.create().type(HikariDataSource::class.java).url(db.jdbcUrl).username(db.username).password(db.password).build()

    @AfterTest
    fun close() { buses.forEach { it.close() }; pools.forEach { it.close() } }

    private fun record(bus: EventBus) = CopyOnWriteArrayList<DomainEvent>().also { got -> bus.subscribe { got += it } }

    @Test
    fun `an event published on one replica reaches the other`() = suspendTest {
        val got = record(buses[1])
        eventually { publish("setting.changed"); got.any { it.type == "setting.changed" } }
    }

    @Test
    fun `the trace context of an event reaches the other replica`() = suspendTest {
        val got = record(buses[1])
        val parent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        eventually { buses[0].publish(DomainEvent("traced", "s", Instant.now(), traceparent = parent)); got.any { it.type == "traced" } }
        kotlin.test.assertEquals(parent, got.first { it.type == "traced" }.traceparent)
    }

    @Test
    fun `a replica that lost its listen connection gets a resync event and later events`() = suspendTest {
        val got = record(buses[1])
        eventually { publish("probe"); got.any { it.type == "probe" } }
        got.clear()
        pools[0].withConnection { c ->
            c.createStatement().use { it.execute("select pg_terminate_backend(pid) from pg_stat_activity where application_name = '${PgEventBus.LISTEN_APPLICATION}'") }
        }
        eventually(10_000, "no resync after the connection loss") { got.any { it.type == EventBus.RESYNC } }
        eventually { publish("after"); got.any { it.type == "after" } }
    }

    @Test
    fun `an event too large for notify reaches the other replica as a resync`() = suspendTest {
        val got = record(buses[1])
        eventually { publish("probe"); got.any { it.type == "probe" } }
        got.clear()
        buses[0].publish(DomainEvent("big", "s", Instant.now(), data = mapOf("text" to "é".repeat(5_000))))
        eventually(5_000, "no resync for the large event") { got.any { it.type == EventBus.RESYNC } }
        kotlin.test.assertTrue(got.none { it.type == "big" })
    }

    private suspend fun publish(type: String) = buses[0].publish(DomainEvent(type, "s", Instant.now()))
}
