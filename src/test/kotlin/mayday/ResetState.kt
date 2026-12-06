package mayday

import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import kotlinx.coroutines.runBlocking
import mayday.agents.domain.secondary.inmemory.ScriptedLlm
import mayday.agents.domain.services.AGENT_RUN_EXECUTOR
import mayday.agents.domain.services.BudgetPause
import mayday.audit.infrastructure.AuditLog
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.secondary.AdapterStore
import mayday.shared.domain.secondary.EventBus
import mayday.shared.domain.secondary.inmemory.MemoryStore
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationContext
import org.springframework.core.Ordered
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.test.context.TestContext
import org.springframework.test.context.TestExecutionListener
import java.time.Instant
import javax.sql.DataSource

/** A test double that a [ComponentTest] puts back to its first state before each test. */
interface Resettable {
    fun reset()
}

/**
 * Gives each test of a [ComponentTest] the state of a new context, and the context stays cached:
 * agent runs finish, test doubles reset, the store and the caches are empty, and the startup seed runs again.
 */
class ResetState :
    TestExecutionListener,
    Ordered {
    override fun getOrder() = Ordered.LOWEST_PRECEDENCE

    override fun beforeTestMethod(testContext: TestContext) {
        val ctx = testContext.applicationContext
        ctx.getBeanProvider(ScriptedLlm::class.java).ifAvailable { it.gate?.complete(Unit) }
        awaitIdleRuns(ctx)
        ctx.getBeanProvider(AuditLog::class.java).ifAvailable { it.flush() }
        ctx.getBeansOfType(Resettable::class.java).values.forEach { it.reset() }
        ctx.getBeanProvider(InMemorySpanExporter::class.java).ifAvailable { it.reset() }
        val store = ctx.getBean(AdapterStore::class.java)
        if (store is MemoryStore) store.clear() else truncate(ctx.getBean(DataSource::class.java))
        ctx.getBean(CacheManager::class.java).let { c -> c.cacheNames.forEach { c.getCache(it)?.invalidate() } }
        ctx.getBean(BudgetPause::class.java).end()
        runBlocking { ctx.getBean(EventBus::class.java).publish(DomainEvent(EventBus.RESYNC, null, Instant.now())) }
        if (store is MemoryStore) {
            val args: ApplicationArguments = DefaultApplicationArguments()
            ctx.getBeansOfType(ApplicationRunner::class.java).values.forEach { it.run(args) }
        }
        if (testContext.testClass.declaredFields.any { it.type == Fixture::class.java }) ctx.getBean(Fixture::class.java).seed()
    }

    private fun awaitIdleRuns(ctx: ApplicationContext) {
        val pool = ctx.getBean(AGENT_RUN_EXECUTOR, ThreadPoolTaskExecutor::class.java).threadPoolExecutor
        runBlocking {
            eventually(
                10_000,
                "agent runs of the previous test did not finish",
            ) { pool.activeCount == 0 && pool.queue.isEmpty() }
        }
    }

    private fun truncate(dataSource: DataSource) =
        dataSource.connection.use { c ->
            c.createStatement().use { s ->
                val tables = ArrayList<String>()
                s.executeQuery(TABLES).use { while (it.next()) tables += it.getString(1) }
                val sequences = ArrayList<String>()
                s.executeQuery(SEQUENCES).use { while (it.next()) sequences += it.getString(1) }
                s.execute("truncate ${tables.joinToString()} restart identity cascade")
                sequences.forEach { s.execute("alter sequence $it restart") }
            }
        }

    private companion object {
        const val TABLES =
            "select quote_ident(table_name) from information_schema.tables " +
                "where table_schema = current_schema() and table_type = 'BASE TABLE' and table_name <> 'flyway_schema_history'"
        const val SEQUENCES =
            "select quote_ident(sequence_name) from information_schema.sequences where sequence_schema = current_schema()"
    }
}
