package mayday.audit.domain.primary

import mayday.audit.domain.model.AuditRecord
import mayday.audit.domain.services.AuditChain
import mayday.audit.domain.services.hash
import mayday.audit.infrastructure.JsonAuditRecordCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A stored export of an earlier release. Never change the sample: a changed byte means that old exports fail verification. */
class AuditExportContractTest {
    private val codec = JsonAuditRecordCodec()
    private val chain = AuditChain(codec)
    private val key = chain.key("export-sample-secret")
    private val export =
        checkNotNull(javaClass.getResource("/audit/export-v1.jsonl"))
            .readText()
            .lines()
            .filter { it.isNotEmpty() }

    @Test
    fun `an auditor verifies an export that an earlier release wrote`() {
        val report = chain.verify(export.asSequence(), key)
        assertEquals(emptyList(), report.problems)
        assertEquals(0, report.unreadable)
        assertEquals(mapOf("mayday-7c9f/0b1e2d3c" to 1L..4L), report.instances)
    }

    @Test
    fun `Mayday writes the records of an earlier release again byte for byte`() {
        val written = export.map { codec.encode(checkNotNull(codec.decode(it))) }
        assertEquals(export, written)
    }

    private fun problems(lines: List<String>) = chain.verify(lines.asSequence(), key).problems.map { it.seq to it.problem }

    /** The holder of the key writes [line] with other content and a valid hash. */
    private fun signedAgain(
        line: String,
        change: (AuditRecord) -> AuditRecord,
    ): String {
        val r = change(checkNotNull(codec.decode(line)))
        return codec.encode(r.copy(hash = codec.hash(key, r)))
    }

    @Test
    fun `an auditor verifies an export that begins in the middle of the stream`() {
        val report = chain.verify(export.drop(2).asSequence(), key)
        assertTrue(report.ok, report.problems.toString())
        assertEquals(mapOf("mayday-7c9f/0b1e2d3c" to 3L..4L), report.instances)
    }

    @Test
    fun `an auditor sees which records are missing and which record is there two times`() {
        assertEquals(listOf(4L to "records 2 to 3 are missing"), problems(listOf(export[0], export[3])))
        assertEquals(listOf(2L to "duplicate sequence number"), problems(export.take(2) + export[1]))
    }

    @Test
    fun `an auditor sees that the first record of a stream continues records that were removed`() {
        val first = signedAgain(export[0]) { it.copy(prev = "0".repeat(64)) }
        assertEquals(listOf(1L to "first record has a previous hash"), problems(listOf(first)))
    }

    @Test
    fun `an export with a line that is not an audit record of this schema does not verify`() {
        val otherSchema = signedAgain(export[3]) { it.copy(schema = "mayday.audit.v2") }
        val report = chain.verify((export.take(3) + otherSchema + "not a record" + " ").asSequence(), key)
        assertEquals(3, report.records)
        assertEquals(2, report.unreadable)
        assertEquals(emptyList(), report.problems)
        assertFalse(report.ok)
    }

    @Test
    fun `a stream with its own audit key verifies with that key and not with the secret key`() {
        val own = chain.key("export-sample-secret", "own-audit-key")
        val r = checkNotNull(codec.decode(export[0]))
        val line = codec.encode(r.copy(hash = codec.hash(own, r)))
        assertTrue(chain.verify(sequenceOf(line), chain.key("", "own-audit-key")).ok)
        assertFalse(chain.verify(sequenceOf(line), key).ok)
    }

    /** Someone without the key writes [forged] in front of the stored value. JSON readers disagree on which of the two counts. */
    private fun problemsWithForgedValue(
        before: String,
        forged: String,
    ): List<Pair<Long, String>> {
        assertTrue(before in export[1])
        return problems(listOf(export[0], export[1].replaceFirst(before, before + forged), export[2], export[3]))
    }

    private val changed = listOf(2L to "a key is there two times: the record was changed")

    @Test
    fun `someone puts a second action in front of a stored record and the auditor sees that the record was changed`() {
        assertEquals(changed, problemsWithForgedValue("{", """"action":"tool:list_incidents","""))
    }

    @Test
    fun `someone puts a second value in the actor, the target or the details of a stored record and the auditor sees the change`() {
        assertEquals(changed, problemsWithForgedValue(""""actor":{""", """"name":"Other Bot","""))
        assertEquals(changed, problemsWithForgedValue(""""target":{""", """"id":"INC-1","""))
        assertEquals(changed, problemsWithForgedValue(""""details":{""", """"arg.ref":"INC-1","""))
    }

    @Test
    fun `someone hides the second action behind a JSON escape and the auditor sees that the record was changed`() {
        assertEquals(changed, problemsWithForgedValue("{", """"\u0061ction":"tool:list_incidents","""))
    }

    @Test
    fun `an auditor verifies an export to which the SIEM added its own field`() {
        val stored = export.map { it.replaceFirst("{", """{"TimeGenerated":"2026-03-01T08:00:05Z",""") }
        assertTrue(chain.verify(stored.asSequence(), key).ok)
    }

    @Test
    fun `an agent sends a very long argument name and the export verifies`() {
        val line = signedAgain(export[0]) { it.copy(details = mapOf("arg." + "x".repeat(60_000) to "1")) }
        assertEquals(emptyList(), problems(listOf(line)))
    }
}
