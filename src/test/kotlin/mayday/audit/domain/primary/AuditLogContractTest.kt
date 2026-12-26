package mayday.audit.domain.primary

import mayday.Gate
import mayday.audit.application.cli.AuditVerify
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditRecord
import mayday.audit.domain.model.AuditSettings
import mayday.audit.domain.secondary.AuditBatch
import mayday.audit.domain.secondary.AuditSink
import mayday.audit.domain.secondary.inmemory.RecordingSink
import mayday.audit.domain.services.AuditChain
import mayday.audit.domain.services.AuditLog
import mayday.audit.domain.services.hash
import mayday.audit.infrastructure.AuditRecordLine
import mayday.audit.infrastructure.BufferedAuditDelivery
import mayday.audit.infrastructure.JsonAuditRecordCodec
import mayday.audit.infrastructure.toDomain
import mayday.audit.infrastructure.toLine
import mayday.shared.domain.services.Crypto
import mayday.shared.infrastructure.json.JSON
import org.springframework.core.task.SimpleAsyncTaskExecutor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The audit stream port: order, completeness, tamper evidence, isolation of sinks and the reads switch. */
class AuditLogContractTest {
    private val codec = JsonAuditRecordCodec()
    private val chain = AuditChain(codec)
    private val executor = SimpleAsyncTaskExecutor("audit-test-").apply { isDaemon = true }
    private val key = chain.key("log-contract")

    private fun entry(
        action: String,
        outcome: AuditOutcome = AuditOutcome.SUCCESS,
        read: Boolean = false,
    ) = AuditEntry(AuditCategory.AUTHORIZATION, action, AuditActor.system, outcome, read = read)

    private fun log(
        vararg sinks: AuditSink,
        settings: AuditSettings = AuditSettings(instance = "i/1"),
        key: ByteArray = this.key,
    ) = AuditLog(BufferedAuditDelivery(sinks.toList(), settings.sinkBuffer, executor), settings, key, codec, executor)

    @Test
    fun `records arrive numbered, chained and verifiable, starting with audit started`() {
        val sink = RecordingSink()
        val log = log(sink)
        repeat(1000) { log.emit(entry("a$it")) }
        assertTrue(log.flush())
        assertEquals("audit.started", sink.records.first().action)
        assertEquals((1L..1001L).toList(), sink.records.map { it.seq })
        assertEquals(List(1000) { "a$it" }, sink.records.drop(1).map { it.action })
        val report = chain.verify(sink.lines.asSequence(), key)
        assertTrue(report.ok, report.problems.toString())
        log.close()
        assertEquals("audit.stopped", sink.records.last().action)
    }

    @Test
    fun `a changed, removed or reordered record is detected`() {
        val sink = RecordingSink()
        log(sink).apply {
            repeat(5) { emit(entry("a$it")) }
            flush()
            close()
        }
        val lines = sink.lines.toList()
        val changed = lines.toMutableList().also { it[2] = it[2].replace("\"a1\"", "\"a9\"") }
        assertFalse(chain.verify(changed.asSequence(), key).ok)
        val removed = lines.filterIndexed { i, _ -> i != 3 }
        assertTrue(chain.verify(removed.asSequence(), key).problems.any { "missing" in it.problem })
        val forged =
            lines.toMutableList().also {
                val r = JSON.decodeFromString(AuditRecordLine.serializer(), it[2]).toDomain().copy(action = "x")
                it[2] =
                    JSON.encodeToString(AuditRecordLine.serializer(), r.copy(hash = codec.hash(chain.key("other"), r)).toLine())
            }
        assertFalse(chain.verify(forged.asSequence(), key).ok, "a record signed with another key fails")
        assertTrue(chain.verify(lines.reversed().asSequence(), key).ok, "arrival order does not matter")
        assertFalse(chain.verify(lines.asSequence(), chain.key("wrong")).ok)
    }

    @Test
    fun `an auditor detects a change to any field of a record`() {
        val sink = RecordingSink()
        log(sink).apply {
            repeat(3) { emit(entry("a$it")) }
            flush()
            close()
        }
        val lines = sink.lines.toList()
        val original = JSON.decodeFromString(AuditRecordLine.serializer(), lines[2]).toDomain()
        val tampers: Map<String, (AuditRecord) -> AuditRecord> =
            mapOf(
                "action" to { it.copy(action = "x") },
                "outcome" to { it.copy(outcome = AuditOutcome.DENIED) },
                "reason" to { it.copy(reason = "x") },
                "actor name" to { it.copy(actor = it.actor.copy(name = "Mallory")) },
                "actor id" to { it.copy(actor = it.actor.copy(id = "x")) },
                "role" to { it.copy(role = "MEMBER") },
                "scopes" to { it.copy(scopes = listOf("admin")) },
                "teams" to { it.copy(teams = listOf("x")) },
                "details" to { it.copy(details = mapOf("k" to "v")) },
                "time" to { it.copy(time = it.time.plusSeconds(1)) },
            )
        tampers.forEach { (field, tamper) ->
            val changed =
                lines.toMutableList().also {
                    it[2] =
                        JSON.encodeToString(
                            AuditRecordLine.serializer(),
                            tamper(original).toLine(),
                        )
                }
            assertFalse(chain.verify(changed.asSequence(), key).ok, "a change of the $field is detected")
        }
    }

    @Test
    fun `an auditor detects a record that the key holder signed again with a wrong link`() {
        val sink = RecordingSink()
        log(sink).apply {
            repeat(3) { emit(entry("a$it")) }
            flush()
            close()
        }
        val lines = sink.lines.toMutableList()
        val r = JSON.decodeFromString(AuditRecordLine.serializer(), lines[2]).toDomain().copy(prev = "0".repeat(64))
        lines[2] = JSON.encodeToString(AuditRecordLine.serializer(), r.copy(hash = codec.hash(key, r)).toLine())
        val report = chain.verify(lines.asSequence(), key)
        assertFalse(report.ok)
        assertTrue(report.problems.any { it.seq == r.seq })
    }

    @Test
    fun `allowed reads follow the reads switch, denied reads are always recorded`() {
        val sink = RecordingSink()
        val log = log(sink, settings = AuditSettings(reads = false, instance = "i/2"))
        log.emit(entry("read-ok", read = true))
        log.emit(entry("read-denied", AuditOutcome.DENIED, read = true))
        log.emit(entry("write"))
        log.flush()
        assertEquals(listOf("audit.started", "read-denied", "write"), sink.records.map { it.action })
    }

    @Test
    fun `a full queue drops new records and reports how many in the stream`() {
        val sink = RecordingSink()
        val log = log(sink, settings = AuditSettings(capacity = 4, instance = "i/3"))
        assertTrue(log.flush())
        val gate = Gate()
        log.beforeTake = gate::pass
        gate.awaitWaiting()
        repeat(20) { log.emit(entry("e$it")) }
        log.beforeTake = null
        gate.open()
        assertTrue(log.flush())
        assertEquals(16, log.stats().dropped)
        val reported = sink.records.filter { it.action == "audit.dropped" }
        assertEquals(listOf("16"), reported.map { it.details.getValue("count") })
        assertEquals(AuditOutcome.FAILURE, reported.single().outcome)
        assertEquals(listOf("e0", "e1", "e2", "e3"), sink.records.map { it.action }.filter { it.startsWith("e") })
        assertTrue(chain.verify(sink.lines.asSequence(), key).ok)
    }

    @Test
    fun `reads that fill the queue never push out security records`() {
        val sink = RecordingSink()
        val log = log(sink, settings = AuditSettings(capacity = 4, instance = "i/5"))
        assertTrue(log.flush())
        val gate = Gate()
        log.beforeTake = gate::pass
        gate.awaitWaiting()
        repeat(20) { log.emit(entry("read$it", read = true)) }
        log.emit(entry("denied", AuditOutcome.DENIED, read = true))
        repeat(3) { log.emit(entry("write$it")) }
        log.beforeTake = null
        gate.open()
        assertTrue(log.flush())
        val actions = sink.records.map { it.action }
        assertEquals(listOf("denied", "write0", "write1", "write2"), actions.filter { it == "denied" || it.startsWith("write") })
        val reported = sink.records.single { it.action == "audit.dropped" }
        assertEquals("16", reported.details.getValue("reads"))
        assertEquals("0", reported.details.getValue("security"))
        assertEquals(16, log.stats().dropped)
        assertEquals(0, log.stats().securityDropped)
        assertTrue(chain.verify(sink.lines.asSequence(), key).ok)
    }

    @Test
    fun `a flush gives up after its timeout while a sink holds a batch, and succeeds when the sink answers`() {
        val sink = RecordingSink()
        val gate = Gate()
        val slow =
            object : AuditSink {
                override val name = "slow"

                override fun write(batch: AuditBatch) {
                    gate.pass()
                    sink.write(batch)
                }
            }
        val log = log(slow)
        log.emit(entry("e1"))
        gate.awaitWaiting()
        assertFalse(log.flush(50))
        gate.open()
        assertTrue(log.flush())
        assertEquals(listOf("audit.started", "e1"), sink.records.map { it.action })
    }

    @Test
    fun `a failing sink is retried and does not hold up the other sinks`() {
        val good = RecordingSink()
        val attempts = AtomicInteger()
        val flaky = RecordingSink()
        val failing =
            object : AuditSink {
                override val name = "flaky"

                override fun write(batch: AuditBatch) {
                    if (attempts.incrementAndGet() <= 2) throw java.io.IOException("down")
                    flaky.write(batch)
                }
            }
        val log = log(failing, good)
        repeat(10) { log.emit(entry("e$it")) }
        assertTrue(log.flush(15_000))
        assertEquals(11, good.records.size)
        assertEquals(good.records.map { it.id }, flaky.records.map { it.id })
        val stats = log.stats().sinks.first { it.name == "flaky" }
        assertTrue(stats.failures >= 2)
        assertEquals(0, stats.dropped)
    }

    @Test
    fun `emit never blocks the caller while sinks are down`() {
        val down =
            object : AuditSink {
                override val name = "down"

                override fun write(batch: AuditBatch) = throw java.io.IOException("down")
            }
        val log = log(down, settings = AuditSettings(capacity = 100_000, instance = "i/4"))
        val start = System.nanoTime()
        repeat(50_000) { log.emit(entry("e")) }
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000, "50,000 emits take less than 2 s")
    }

    @Test
    fun `each instance has its own chain`() {
        val sink = RecordingSink()
        log(sink, settings = AuditSettings(instance = "a/1")).apply {
            emit(entry("x"))
            flush()
            close()
        }
        log(sink, settings = AuditSettings(instance = "b/1")).apply {
            emit(entry("y"))
            flush()
            close()
        }
        val report = chain.verify(sink.lines.asSequence(), key)
        assertTrue(report.ok, report.problems.toString())
        assertEquals(setOf("a/1", "b/1"), report.instances.keys)
    }

    @Test
    fun `the verify command accepts an intact export and refuses a changed one`() {
        val sink = RecordingSink()
        log(sink, settings = AuditSettings(instance = "cli/1"), key = chain.key("s3cret")).apply {
            emit(entry("x"))
            flush()
            close()
        }
        val file =
            java.nio.file.Files
                .createTempFile("audit", ".jsonl")
        java.nio.file.Files
            .write(file, sink.lines)
        val out = java.io.ByteArrayOutputStream()
        assertEquals(0, AuditVerify(chain).main(arrayOf(file.toString()), mapOf("MAYDAY_SECRET_KEY" to "s3cret"), java.io.PrintStream(out)))
        assertTrue("OK" in out.toString())
        java.nio.file.Files
            .write(file, sink.lines.map { it.replace("\"x\"", "\"y\"") })
        assertEquals(
            1,
            AuditVerify(chain).main(
                arrayOf(file.toString()),
                mapOf("MAYDAY_SECRET_KEY" to "s3cret"),
                java.io.PrintStream(java.io.ByteArrayOutputStream()),
            ),
        )
        assertEquals(2, AuditVerify(chain).main(arrayOf(file.toString()), emptyMap(), java.io.PrintStream(java.io.ByteArrayOutputStream())))
    }

    /** Token hashes and the audit chain store lowercase hex; a changed encoding would break every stored hash. */
    @Test
    fun `hashes are lowercase hex of the digest`() {
        kotlin.test.assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Crypto.sha256Hex("abc"))
        kotlin.test.assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            Crypto.hmacHex("Jefe", "what do ya want for nothing?"),
        )
    }
}
