package mayday.infrastructure.postgres

import io.micrometer.core.instrument.binder.MeterBinder
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.sql.SQLException
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mayday.MaydayProperties
import mayday.alerting.domain.model.AlertFilter
import mayday.infrastructure.testcontainers.Postgres
import mayday.shared.domain.model.Unavailable
import mayday.shared.ports.secondary.Telemetry
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.jdbc.autoconfigure.metrics.DataSourcePoolMetricsAutoConfiguration
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.assertj.AssertableApplicationContext
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration

/** The data sources of the PostgreSQL adapter, as application.yaml configures them, keep database connections short under load. */
class DataSourceContractTest {
    private val db = Postgres

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(MaydayProperties::class)
    class Properties

    private fun context(url: String = db.jdbcUrl, vararg properties: String, test: suspend (AssertableApplicationContext) -> Unit) {
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Properties::class.java)
            .withConfiguration(AutoConfigurations.of(PostgresConfiguration::class.java, DataSourcePoolMetricsAutoConfiguration::class.java))
            .withBean(Telemetry::class.java, { Telemetry.noop })
            .withBean(SimpleMeterRegistry::class.java)
            .withPropertyValues("mayday.database.url=$url", "mayday.database.user=${db.username}", "mayday.database.password=${db.password}",
                "mayday.secret-key=" + "k".repeat(32), *properties)
            .run { ctx -> runBlocking { test(ctx) } }
    }

    private val AssertableApplicationContext.dataSource get() = getBean(DataSource::class.java)

    @Test
    fun `a statement that runs longer than the statement timeout is cancelled by the server and is unavailable`() = context { ctx ->
        val start = System.nanoTime()
        assertFailsWith<Unavailable> { ctx.dataSource.withConnection { c -> c.createStatement().use { it.execute("select pg_sleep(10)") } } }
        assertTrue(ms(start) < 4_500, "cancelled after ${ms(start)} ms")
    }

    @Test
    fun `a caller that finds no free connection fails fast with unavailable`() = context(properties = arrayOf("mayday.database.pool=1")) { ctx ->
        coroutineScope {
            val holder = async { ctx.dataSource.withConnection { c -> c.createStatement().use { it.execute("select pg_sleep(2.8)") } } }
            delay(300)
            val start = System.nanoTime()
            assertFailsWith<Unavailable> { ctx.dataSource.withConnection { } }
            assertTrue(ms(start) < 2_500, "failed after ${ms(start)} ms")
            holder.await()
        }
    }

    @Test
    fun `an error in the statement itself stays the same error`() = context { ctx ->
        val e = assertFailsWith<SQLException> { ctx.dataSource.withConnection { c -> c.createStatement().use { it.execute("select * from no_such_table") } } }
        assertEquals("42P01", e.sqlState)
    }

    @Test
    fun `list queries keep working while every report connection is busy`() =
        context(db.migratedSchema(), "mayday.database.report-pool=1") { ctx ->
            val reports = ctx.getBean("reportsDataSource", DataSource::class.java)
            val store = ctx.getBean(PostgresStore::class.java)
            coroutineScope {
                val busy = async { reports.withConnection { c -> c.createStatement().use { it.execute("select pg_sleep(2)") } } }
                delay(300)
                val start = System.nanoTime()
                store.alerts.list(AlertFilter(), null, 50)
                assertTrue(ms(start) < 500, "list waited ${ms(start)} ms for a report")
                busy.await()
            }
        }

    @Test
    fun `both pools report active, idle, pending and maximum connections and the acquire time`() = context { ctx ->
        val registry = ctx.getBean(SimpleMeterRegistry::class.java)
        ctx.getBeansOfType(MeterBinder::class.java).values.forEach { it.bindTo(registry) }
        ctx.dataSource.withConnection { }
        ctx.getBean("reportsDataSource", DataSource::class.java).withConnection { }
        for (pool in listOf("mayday", "mayday-reports"))
            for (name in listOf("hikaricp.connections.active", "hikaricp.connections.idle", "hikaricp.connections.pending", "hikaricp.connections.max"))
                assertNotNull(registry.find(name).tag("pool", pool).gauge(), "$name of $pool")
        assertTrue(registry.get("hikaricp.connections.acquire").tag("pool", "mayday").timer().count() >= 1)
        assertEquals(20.0, registry.get("hikaricp.connections.max").tag("pool", "mayday").gauge().value())
    }

    private fun ms(startNs: Long) = (System.nanoTime() - startNs) / 1_000_000
}
