package mayday.audit.domain.secondary

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditParty
import mayday.audit.domain.model.AuditSettings
import mayday.audit.domain.secondary.inmemory.RecordingSink
import mayday.audit.domain.services.AuditChain
import mayday.audit.domain.services.AuditLog
import mayday.audit.infrastructure.BufferedAuditDelivery
import mayday.audit.infrastructure.JsonAuditRecordCodec
import mayday.shared.domain.model.Ids
import mayday.shared.infrastructure.json.JSON
import org.springframework.core.task.SimpleAsyncTaskExecutor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Every audit sink adapter passes this contract: the destination receives every record of a batch unchanged and in order,
 * so the hash chain verifies there; a refused delivery throws, so the audit log retries it.
 */
abstract class AuditSinkContract {
    private val codec = JsonAuditRecordCodec()
    private val chain = AuditChain(codec)
    protected val key = chain.key("sink-contract")

    /** The sink under test that delivers to a working destination. */
    protected abstract fun sink(): AuditSink

    /** The JSON lines the destination holds, in arrival order. */
    protected abstract fun received(): List<String>

    /** A sink whose destination refuses or cannot take the batch. */
    protected abstract fun broken(): AuditSink

    protected fun batch(
        n: Int,
        quote: String = "plain",
    ): AuditBatch {
        val rec = RecordingSink()
        val executor = SimpleAsyncTaskExecutor("audit-test-").apply { isDaemon = true }
        val settings = AuditSettings(instance = "contract/1")
        val log = AuditLog(BufferedAuditDelivery(listOf(rec), settings.sinkBuffer, executor), settings, key, codec, executor)
        repeat(n) {
            log.emit(
                AuditEntry(
                    AuditCategory.AUTHORIZATION,
                    "grpc:IncidentService/DeclareIncident",
                    AuditActor(
                        AuditParty("agent", "a$it", "Agent \"$quote\""),
                        AuditParty("user", "u1", "Ann", "ann@example.com"),
                        runId = Ids.new(),
                    ),
                    if (it % 2 == 0) AuditOutcome.SUCCESS else AuditOutcome.DENIED,
                    details = mapOf("line" to "a\nb\t\\c"),
                ),
            )
        }
        assertTrue(log.flush())
        log.close()
        val records = rec.records.toList()
        return AuditBatch(records, rec.lines.toList())
    }

    @Test
    fun `the destination receives every record unchanged and in order`() {
        val b = batch(25)
        sink().write(b)
        val got = received()
        assertEquals(b.size, got.size)
        val ids =
            got.map {
                JSON
                    .parseToJsonElement(it)
                    .jsonObject["id"]!!
                    .jsonPrimitive.content
            }
        assertEquals(b.records.map { it.id }, ids)
        val report = chain.verify(got.asSequence(), key)
        assertTrue(report.ok, report.problems.toString())
    }

    @Test
    fun `special characters survive delivery`() {
        val b = batch(3, quote = "x\"y\\z</script>ü")
        sink().write(b)
        assertTrue(chain.verify(received().asSequence(), key).ok)
    }

    @Test
    fun `a refused delivery throws so the log retries`() {
        assertFailsWith<Exception> { broken().write(batch(2)) }
    }
}
