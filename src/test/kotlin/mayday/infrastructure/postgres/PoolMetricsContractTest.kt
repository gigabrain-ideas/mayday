package mayday.infrastructure.postgres

import mayday.infrastructure.testcontainers.Postgres
import kotlin.test.Test
import kotlin.test.assertEquals

/** The connection pool reports its state to the meter registry, so dashboards show pool saturation under load. */
class PoolMetricsContractTest {
    @org.junit.jupiter.api.Test
    fun `the pool reports active, idle and pending connections and the acquire time`() {
        val db = Postgres
        val registry = io.micrometer.core.instrument.simple.SimpleMeterRegistry()
        Pool.of(db.jdbcUrl, db.username, db.password, 2, com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory(registry)).use { pool ->
            pool.dataSource.connection.use { }
            for (name in listOf("hikaricp.connections.active", "hikaricp.connections.idle", "hikaricp.connections.pending", "hikaricp.connections.max"))
                kotlin.test.assertNotNull(registry.find(name).tag("pool", "mayday").gauge(), name)
            kotlin.test.assertTrue(registry.get("hikaricp.connections.acquire").tag("pool", "mayday").timer().count() >= 1)
            kotlin.test.assertEquals(2.0, registry.get("hikaricp.connections.max").gauge().value())
        }
    }
}
