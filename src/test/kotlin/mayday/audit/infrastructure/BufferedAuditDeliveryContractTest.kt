package mayday.audit.infrastructure

import mayday.Gate
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.secondary.AuditBatch
import mayday.audit.domain.secondary.AuditSink
import mayday.audit.domain.secondary.inmemory.RecordingSink
import mayday.audit.domain.services.HashChain
import org.springframework.core.task.SimpleAsyncTaskExecutor
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BufferedAuditDeliveryContractTest {
    private val codec = JsonAuditRecordCodec()
    private val chain = HashChain("i/1", "key".toByteArray(), codec)

    private fun batch(action: String): AuditBatch {
        val record = chain.append(AuditEntry(AuditCategory.SYSTEM, action, AuditActor.system), Instant.EPOCH, null)
        return AuditBatch(listOf(record), listOf(codec.encode(record)))
    }

    @Test
    fun `a sink that is down keeps records up to its buffer, then loses the oldest waiting ones and counts them`() {
        val received = RecordingSink()
        val gate = Gate()
        val slow =
            object : AuditSink {
                override val name = "slow"

                override fun write(batch: AuditBatch) {
                    gate.pass()
                    received.write(batch)
                }
            }
        BufferedAuditDelivery(listOf(slow), 4, SimpleAsyncTaskExecutor("audit-test-").apply { isDaemon = true }).use { delivery ->
            delivery.offer(batch("a1"))
            gate.awaitWaiting()
            listOf("a2", "a3", "a4").forEach { delivery.offer(batch(it)) }
            assertEquals(0, delivery.stats().single().dropped)
            assertEquals(4, delivery.stats().single().pending)
            delivery.offer(batch("a5"))
            assertEquals(1, delivery.stats().single().dropped)
            gate.open()
            assertTrue(delivery.flush(10_000))
            assertEquals(listOf("a1", "a3", "a4", "a5"), received.records.map { it.action })
            assertEquals(4, delivery.stats().single().delivered)
        }
    }
}
